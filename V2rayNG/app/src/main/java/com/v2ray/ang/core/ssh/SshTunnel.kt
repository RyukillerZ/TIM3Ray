package com.v2ray.ang.core.ssh

import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.network.sockets.port
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.copyAndClose
import io.ktor.utils.io.discard
import io.ktor.utils.io.readByte
import io.ktor.utils.io.readFully
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.connectbot.sshlib.SshClient
import org.connectbot.sshlib.transport.Transport
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * TIM3Ray SSH tunnel (HTTP Injector style): one SSH login to the user's own server, offered to
 * Xray as a SOCKS5 server on 127.0.0.1 with a random username and password. Xray keeps doing
 * everything else (TUN, hotspot proxy, routing, adblock, DNS); only its "proxy" outbound points here.
 *
 * - TCP: each SOCKS CONNECT becomes an SSH direct-tcpip channel. Flow control is per channel, so a
 *   paused download never stalls the other connections.
 * - UDP: SOCKS UDP ASSOCIATE goes to badvpn-udpgw on the server, when [SshSettings.udpgwPort] is set.
 * - Battery: no polling. After a drop the session is rebuilt only when a new connection needs it,
 *   with a growing pause after failures. The udpgw keep-alive runs only while UDP is in use.
 *
 * Owned by the app's core lifecycle; [stop] releases everything and may be called repeatedly.
 */
class SshTunnel(
    val settings: SshSettings,
    private val log: SshLogger,
    private val listener: Listener,
) {
    interface Listener {
        /** The first login of this tunnel succeeded. */
        fun onConnected()

        /** The first login failed. Later drops are retried on demand and not reported here. */
        fun onFirstConnectFailed(error: SshTunnelException)
    }

    val socksUser: String = randomToken()
    val socksPass: String = randomToken()

    @Volatile
    var localPort: Int = 0
        private set

    private val executor = Executors.newCachedThreadPool { r -> Thread(r, "tim3-ssh").apply { isDaemon = true } }
    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val selector = SelectorManager(dispatcher)
    private var server: ServerSocket? = null

    @Volatile
    private var stopped = false

    private val connectMutex = Mutex()

    @Volatile
    private var client: SshClient? = null

    @Volatile
    private var transport: SocketTransport? = null
    private var failures = 0
    private var retryAt = 0L
    private val activeChannels = AtomicInteger()
    private val udpgw = UdpgwMux()
    private val associationIds = AtomicInteger()

    /** Binds the loopback SOCKS server (fast, local) and starts the first login in the background. */
    fun start(): Int {
        val bound = runBlocking(dispatcher) {
            withTimeout(5_000L) { aSocket(selector).tcp().bind("127.0.0.1", 0) }
        }
        server = bound
        localPort = bound.localAddress.port()
        log("SSH: tunnel for $settings on 127.0.0.1:$localPort", null)
        scope.launch { acceptLoop(bound) }
        scope.launch { firstConnect() }
        return localPort
    }

    /** Releases sockets, the SSH session and threads. Safe from the main thread and repeatable. */
    fun stop() {
        if (stopped) return
        stopped = true
        scope.cancel()
        try {
            server?.close()
        } catch (_: Exception) {
        }
        transport?.closeNow()
        udpgw.closeNow()
        val last = client
        client = null
        try {
            selector.close()
        } catch (_: Exception) {
        }
        // The socket is already closed, so this only releases the library's own coroutines.
        thread(name = "tim3-ssh-stop", isDaemon = true) {
            try {
                if (last != null) runBlocking { withTimeoutOrNull(2_000L) { last.disconnect() } }
            } catch (_: Exception) {
            }
            dispatcher.close()
        }
        log("SSH: tunnel stopped", null)
    }

    // ── SSH session ────────────────────────────────────────────────────────────

    private suspend fun firstConnect() {
        try {
            connectMutex.withLock { connectLocked() }
            if (!stopped) listener.onConnected()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = e as? SshTunnelException
                ?: SshTunnelException(SshFailure.HANDSHAKE_FAILED, e.message ?: e.javaClass.simpleName, e)
            log("SSH: login failed: ${error.message}", null)
            failures = 1
            retryAt = System.currentTimeMillis() + backoffMs(failures)
            if (!stopped) listener.onFirstConnectFailed(error)
        }
    }

    private suspend fun connectLocked(): SshClient {
        client?.let { return it }
        val c = SshLogin.connect(settings, dispatcher, log) { transport = it }
        if (stopped) {
            transport?.closeNow()
            throw CancellationException("tunnel stopped")
        }
        client = c
        failures = 0
        log("SSH: logged in to ${settings.host}:${settings.port}", null)
        scope.launch {
            val cause = c.disconnectedFlow.first()
            onDropped(c, cause)
        }
        return c
    }

    private fun onDropped(c: SshClient, cause: Throwable?) {
        if (client !== c) return
        client = null
        udpgw.reset()
        log("SSH: connection dropped (${cause?.message ?: "closed by the server"}); reconnects on next use", null)
        scope.launch { withTimeoutOrNull(2_000L) { c.disconnect() } }
    }

    /** A logged-in session, rebuilding a dropped one; null while pausing after a failed attempt. */
    internal suspend fun ensureClient(): SshClient? {
        client?.let { return it }
        if (stopped) return null
        return connectMutex.withLock {
            client?.let { return@withLock it }
            if (System.currentTimeMillis() < retryAt) return@withLock null
            try {
                connectLocked()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures++
                val wait = backoffMs(failures)
                retryAt = System.currentTimeMillis() + wait
                log("SSH: reconnect failed (${e.message}); next try in ${wait / 1000} s", null)
                null
            }
        }
    }

    /** A channel could not even be opened in time: treat the session as dead. */
    private fun invalidate(c: SshClient) {
        if (client !== c) return
        client = null
        udpgw.reset()
        transport?.closeNow()
        log("SSH: session not answering; reconnecting", null)
        scope.launch { withTimeoutOrNull(2_000L) { c.disconnect() } }
    }

    private fun backoffMs(failures: Int): Long = minOf(30_000L, 2_000L shl (failures - 1).coerceIn(0, 4))

    // ── SOCKS5 server for Xray ─────────────────────────────────────────────────

    private suspend fun acceptLoop(server: ServerSocket) {
        while (scope.isActive && !stopped) {
            val socket = try {
                server.accept()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stopped) return
                log("SSH: accept failed: ${e.message}", e)
                delay(200L)
                continue
            }
            scope.launch { handleSocks(socket) }
        }
    }

    private suspend fun handleSocks(socket: Socket) {
        val input = socket.openReadChannel()
        val output = socket.openWriteChannel(autoFlush = true)
        try {
            if (!authenticate(input, output)) return
            if (input.readByte().toInt() != Socks5.VERSION) return
            val command = input.readByte().toInt()
            input.readByte() // reserved
            val target = readTarget(input) ?: return
            when (command) {
                Socks5.CMD_CONNECT -> handleConnect(target, input, output)
                Socks5.CMD_UDP_ASSOCIATE -> handleUdpAssociate(input, output)
                else -> output.writeFully(Socks5.reply(Socks5.REPLY_COMMAND_NOT_SUPPORTED))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Xray closed the connection; nothing to report.
        } finally {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun authenticate(input: ByteReadChannel, output: ByteWriteChannel): Boolean {
        if (input.readByte().toInt() != Socks5.VERSION) return false
        val methods = ByteArray(input.readByte().toInt() and 0xFF)
        input.readFully(methods)
        if (methods.none { it.toInt() == Socks5.METHOD_USER_PASS }) {
            output.writeFully(byteArrayOf(Socks5.VERSION.toByte(), Socks5.METHOD_NONE_ACCEPTABLE.toByte()))
            return false
        }
        output.writeFully(byteArrayOf(Socks5.VERSION.toByte(), Socks5.METHOD_USER_PASS.toByte()))
        if (input.readByte().toInt() != 1) return false
        val user = ByteArray(input.readByte().toInt() and 0xFF).also { input.readFully(it) }
        val pass = ByteArray(input.readByte().toInt() and 0xFF).also { input.readFully(it) }
        val ok = MessageDigest.isEqual(user, socksUser.toByteArray()) && MessageDigest.isEqual(pass, socksPass.toByteArray())
        output.writeFully(byteArrayOf(1, if (ok) 0 else 1))
        return ok
    }

    private suspend fun readTarget(input: ByteReadChannel): Socks5.Target? {
        val head = when (val atyp = input.readByte().toInt()) {
            Socks5.ATYP_IPV4 -> byteArrayOf(atyp.toByte()) + ByteArray(4).also { input.readFully(it) }
            Socks5.ATYP_IPV6 -> byteArrayOf(atyp.toByte()) + ByteArray(16).also { input.readFully(it) }
            Socks5.ATYP_DOMAIN -> {
                val len = input.readByte()
                byteArrayOf(atyp.toByte(), len) + ByteArray(len.toInt() and 0xFF).also { input.readFully(it) }
            }
            else -> return null
        }
        val buf = head + ByteArray(2).also { input.readFully(it) }
        return Socks5.parseAddress(buf, 0, buf.size)?.first
    }

    private suspend fun handleConnect(target: Socks5.Target, input: ByteReadChannel, output: ByteWriteChannel) {
        var retried = false
        while (true) {
            val c = ensureClient() ?: run {
                output.writeFully(Socks5.reply(Socks5.REPLY_FAILURE))
                return
            }
            val fromServer = ByteChannel(autoFlush = true)
            var answered = false
            val forwarder = withTimeoutOrNull(OPEN_TIMEOUT_MS) {
                c.forwardStream(input, fromServer, target.host, target.port).also { answered = true }
            }
            if (forwarder == null) {
                if (!answered && !retried) {
                    // No answer at all: the session is likely dead (e.g. after a network change).
                    invalidate(c)
                    retried = true
                    continue
                }
                output.writeFully(Socks5.reply(if (answered) Socks5.REPLY_REFUSED else Socks5.REPLY_HOST_UNREACHABLE))
                return
            }
            activeChannels.incrementAndGet()
            try {
                output.writeFully(Socks5.reply(Socks5.REPLY_OK))
                fromServer.copyAndClose(output)
            } finally {
                activeChannels.decrementAndGet()
                forwarder.stop()
            }
            return
        }
    }

    // ── UDP via udpgw ──────────────────────────────────────────────────────────

    private suspend fun handleUdpAssociate(input: ByteReadChannel, output: ByteWriteChannel) {
        if (settings.udpgwPort !in 1..65535) {
            output.writeFully(Socks5.reply(Socks5.REPLY_COMMAND_NOT_SUPPORTED))
            return
        }
        val loopback = InetAddress.getByName("127.0.0.1")
        val socket = withContext(dispatcher) { DatagramSocket(InetSocketAddress(loopback, 0)) }
        val association = UdpAssociation(associationIds.incrementAndGet(), socket)
        try {
            output.writeFully(Socks5.reply(Socks5.REPLY_OK, loopback, socket.localPort))
            val relay = scope.launch { relayFromXray(association) }
            // The association lives as long as Xray keeps the control connection open.
            input.discard()
            relay.cancel()
        } finally {
            socket.close()
            udpgw.forget(association)
        }
    }

    private suspend fun relayFromXray(association: UdpAssociation) {
        val buf = ByteArray(65_535)
        val resolved = HashMap<String, InetAddress>()
        while (scope.isActive) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                withContext(dispatcher) { association.socket.receive(packet) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            val request = Socks5.parseUdp(buf, packet.length) ?: continue
            val target = request.target
            val address = target.address ?: target.domain?.let { domain ->
                resolved[domain] ?: try {
                    withContext(dispatcher) { InetAddress.getByName(domain) }.also { resolved[domain] = it }
                } catch (_: Exception) {
                    null
                }
            } ?: continue
            val data = buf.copyOfRange(request.dataOffset, packet.length)
            udpgw.send(association, packet.socketAddress, address, target.port, data)
        }
    }

    private class UdpAssociation(val id: Int, val socket: DatagramSocket)

    /** One udpgw channel per SSH session, shared by all UDP associations. */
    private inner class UdpgwMux {
        private val mutex = Mutex()
        private val writeMutex = Mutex()
        private var channel: Transport? = null
        private var owner: SshClient? = null
        private val byKey = HashMap<String, Conn>()
        private val byId = HashMap<Int, Conn>()
        private var nextId = 1

        @Volatile
        private var lastUse = 0L

        inner class Conn(val id: Int, val association: UdpAssociation, val key: String) {
            @Volatile
            var replyTo: SocketAddress? = null
        }

        suspend fun send(association: UdpAssociation, from: SocketAddress, dst: InetAddress, port: Int, data: ByteArray) {
            if (data.size > UdpgwCodec.MAX_BODY - 32) return
            val (ch, conn) = mutex.withLock {
                val ch = channelLocked() ?: return
                val key = "${association.id}|${dst.hostAddress}|$port"
                val conn = byKey[key] ?: newConnLocked(association, key) ?: return
                conn.replyTo = from
                ch to conn
            }
            lastUse = System.currentTimeMillis()
            try {
                writeMutex.withLock { ch.write(UdpgwCodec.encode(conn.id, dst, port, data)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                dropChannel(ch)
            }
        }

        private fun newConnLocked(association: UdpAssociation, key: String): Conn? {
            if (nextId > 0xFFFF) {
                // Ids are never reused within one udpgw channel: start a fresh channel next time.
                closeLocked()
                return null
            }
            val conn = Conn(nextId++, association, key)
            byKey[key] = conn
            byId[conn.id] = conn
            return conn
        }

        private suspend fun channelLocked(): Transport? {
            val c = ensureClient() ?: return null
            channel?.let { if (owner === c && it.isConnected) return it }
            closeLocked()
            val factory = c.openDirectTcpipTransport("127.0.0.1", settings.udpgwPort) ?: return null
            val ch = withTimeoutOrNull(OPEN_TIMEOUT_MS) { factory.create() } ?: run {
                log("SSH: udpgw on server port ${settings.udpgwPort} did not open", null)
                return null
            }
            channel = ch
            owner = c
            nextId = 1
            lastUse = System.currentTimeMillis()
            scope.launch { readReplies(ch) }
            scope.launch { keepAlive(ch) }
            log("SSH: udpgw channel open", null)
            return ch
        }

        private suspend fun readReplies(ch: Transport) {
            try {
                while (true) {
                    val body = ch.read(UdpgwCodec.bodyLength(ch.read(2)))
                    val packet = UdpgwCodec.decode(body) ?: continue
                    val address = packet.address ?: continue
                    val conn = mutex.withLock { byId[packet.conId] } ?: continue
                    val to = conn.replyTo ?: continue
                    lastUse = System.currentTimeMillis()
                    val reply = Socks5.udpPacket(address, packet.port, packet.data)
                    try {
                        withContext(dispatcher) { conn.association.socket.send(DatagramPacket(reply, reply.size, to)) }
                    } catch (_: Exception) {
                        // That association has ended; the others continue.
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                dropChannel(ch)
            }
        }

        /**
         * badvpn-udpgw drops a client after about 20 s of silence, so ping every 10 s, but only
         * while UDP was used in the last minute. When idle, let the channel close (no wake-ups);
         * the next datagram opens a new one.
         */
        private suspend fun keepAlive(ch: Transport) {
            while (scope.isActive && channel === ch) {
                delay(KEEPALIVE_UDPGW_MS)
                if (channel !== ch) return
                if (System.currentTimeMillis() - lastUse > IDLE_UDPGW_MS) {
                    dropChannel(ch)
                    return
                }
                try {
                    writeMutex.withLock { ch.write(UdpgwCodec.keepAlive()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    dropChannel(ch)
                    return
                }
            }
        }

        private suspend fun dropChannel(ch: Transport) {
            mutex.withLock { if (channel === ch) closeLocked() }
        }

        suspend fun forget(association: UdpAssociation) {
            mutex.withLock {
                val keys = byKey.values.filter { it.association === association }
                keys.forEach {
                    byKey.remove(it.key)
                    byId.remove(it.id)
                }
            }
        }

        private fun closeLocked() {
            val ch = channel
            channel = null
            owner = null
            byKey.clear()
            byId.clear()
            if (ch != null) scope.launch { withTimeoutOrNull(2_000L) { ch.close() } }
        }

        /** Session dropped: forget the channel (it died with the session). */
        fun reset() {
            scope.launch { mutex.withLock { closeLocked() } }
        }

        fun closeNow() {
            channel = null
            owner = null
        }
    }

    companion object {
        const val OPEN_TIMEOUT_MS = 15_000L
        const val KEEPALIVE_UDPGW_MS = 10_000L
        const val IDLE_UDPGW_MS = 60_000L

        private fun randomToken(): String {
            val bytes = ByteArray(12)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
