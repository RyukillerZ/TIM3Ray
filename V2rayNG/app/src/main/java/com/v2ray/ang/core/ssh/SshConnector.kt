package com.v2ray.ang.core.ssh

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.connectbot.sshlib.transport.Transport
import org.connectbot.sshlib.transport.TransportException
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Log sink of the SSH engine: (message, error). Messages never contain passwords. */
typealias SshLogger = (String, Throwable?) -> Unit

/** Why an SSH tunnel attempt failed; the app shows a matching message. */
enum class SshFailure { HOST_NOT_FOUND, CONNECT_FAILED, TLS_FAILED, NO_SSH_REPLY, HANDSHAKE_FAILED, AUTH_FAILED, TIMEOUT }

class SshTunnelException(val failure: SshFailure, val detail: String, cause: Throwable? = null) :
    IOException("$failure: $detail", cause) {
    companion object {
        /** The [SshTunnelException] in [error]'s cause chain, if any. */
        fun find(error: Throwable?): SshTunnelException? {
            var e = error
            var depth = 0
            while (e != null && depth++ < 10) {
                if (e is SshTunnelException) return e
                e = e.cause
            }
            return null
        }
    }
}

/**
 * Opens the byte stream the SSH session runs on: TCP to the server or HTTP proxy, optional TLS,
 * the payload, optional TLS after it. Blocking socket work runs on [dispatcher].
 */
internal object SshConnector {
    const val CONNECT_TIMEOUT_MS = 15_000
    const val REPLY_TIMEOUT_MS = 20_000

    suspend fun open(settings: SshSettings, dispatcher: CoroutineDispatcher, log: SshLogger): SocketTransport {
        val targetHost = if (settings.hasProxy) settings.proxyHost.trim() else settings.host.trim()
        val targetPort = if (settings.hasProxy) settings.proxyPort else settings.port
        val raw = withContext(dispatcher) { connectTcp(targetHost, targetPort) }
        var socket: Socket = raw
        try {
            if (settings.tls == SshTlsMode.BEFORE_PAYLOAD) {
                socket = withContext(dispatcher) { startTls(raw, settings.effectiveSni(), targetPort) }
            }
            val fragments = SshPayload.expand(settings.effectivePayload(), settings.host.trim(), settings.port)
            if (fragments.isNotEmpty()) {
                val out = socket.getOutputStream()
                for (fragment in fragments) {
                    if (fragment.delayBeforeMs > 0) delay(fragment.delayBeforeMs)
                    // TCP_NODELAY is on, so each write leaves as its own segment, as [split] intends.
                    withContext(dispatcher) {
                        out.write(fragment.bytes)
                        out.flush()
                    }
                }
                log("SSH: payload sent in ${fragments.size} part(s)", null)
            }
            if (settings.tls == SshTlsMode.AFTER_PAYLOAD) {
                if (fragments.isNotEmpty()) {
                    val reply = withContext(dispatcher) { readHttpReply(socket) }
                    log("SSH: proxy reply: $reply", null)
                }
                val inner = socket
                socket = withContext(dispatcher) { startTls(inner, settings.effectiveSni(), targetPort) }
            }
            return SocketTransport(socket, dispatcher, log)
        } catch (e: Exception) {
            closeQuietly(socket)
            closeQuietly(raw)
            throw e
        }
    }

    private fun connectTcp(host: String, port: Int): Socket {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            return socket
        } catch (e: UnknownHostException) {
            closeQuietly(socket)
            throw SshTunnelException(SshFailure.HOST_NOT_FOUND, host, e)
        } catch (e: SocketTimeoutException) {
            closeQuietly(socket)
            throw SshTunnelException(SshFailure.TIMEOUT, "$host:$port", e)
        } catch (e: ConnectException) {
            closeQuietly(socket)
            throw SshTunnelException(SshFailure.CONNECT_FAILED, "$host:$port (${e.message})", e)
        } catch (e: IOException) {
            closeQuietly(socket)
            if (e.cause is UnknownHostException || e.message?.contains("Unable to resolve", true) == true) {
                throw SshTunnelException(SshFailure.HOST_NOT_FOUND, host, e)
            }
            throw SshTunnelException(SshFailure.CONNECT_FAILED, "$host:$port (${e.message})", e)
        }
    }

    /**
     * TLS over [plain] with [sni] as server name. The certificate is not verified: SSH servers behind
     * stunnel use self-signed certificates, and the SSH layer inside does its own encryption.
     * This matches HTTP Injector; the SNI only has to look right to the network in between.
     */
    private fun startTls(plain: Socket, sni: String, port: Int): SSLSocket {
        try {
            val context = SSLContext.getInstance("TLS")
            context.init(null, arrayOf(AcceptAnyCertificate), SecureRandom())
            val ssl = context.socketFactory.createSocket(plain, sni, port, true) as SSLSocket
            if (!isIpLiteral(sni)) {
                val params = ssl.sslParameters
                params.serverNames = listOf(SNIHostName(sni))
                ssl.sslParameters = params
            }
            ssl.soTimeout = REPLY_TIMEOUT_MS
            ssl.startHandshake()
            ssl.soTimeout = 0
            return ssl
        } catch (e: SocketTimeoutException) {
            throw SshTunnelException(SshFailure.TLS_FAILED, "TLS handshake timed out (SNI $sni)", e)
        } catch (e: Exception) {
            throw SshTunnelException(SshFailure.TLS_FAILED, "SNI $sni: ${e.message ?: e.javaClass.simpleName}", e)
        }
    }

    /** Reads one HTTP reply header block (up to the blank line) and returns its status line. */
    private fun readHttpReply(socket: Socket): String {
        val previous = socket.soTimeout
        socket.soTimeout = REPLY_TIMEOUT_MS
        try {
            val input = socket.getInputStream()
            val line = StringBuilder()
            var status: String? = null
            var total = 0
            while (true) {
                val b = input.read()
                if (b < 0) throw SshTunnelException(SshFailure.NO_SSH_REPLY, "proxy closed the connection after the payload")
                if (++total > 32 * 1024) throw SshTunnelException(SshFailure.NO_SSH_REPLY, "proxy reply too long")
                if (b == '\n'.code) {
                    val text = line.toString().trimEnd('\r')
                    if (text.isEmpty()) return status ?: "(empty)"
                    if (status == null) status = text.take(120)
                    line.setLength(0)
                } else {
                    line.append(b.toChar())
                }
            }
        } catch (e: SocketTimeoutException) {
            throw SshTunnelException(SshFailure.NO_SSH_REPLY, "no reply from the proxy after the payload", e)
        } finally {
            if (!socket.isClosed) socket.soTimeout = previous
        }
    }

    private fun isIpLiteral(host: String): Boolean =
        host.contains(':') || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))

    fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
    }

    private object AcceptAnyCertificate : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}

/**
 * [Transport] over a connected socket. Before the SSH version line it skips anything else the
 * server or proxy sends (HTTP replies such as "HTTP/1.1 101 Switching Protocols", or several when a
 * payload holds more than one request), as RFC 4253 section 4.2 allows.
 */
internal class SocketTransport(
    private val socket: Socket,
    private val dispatcher: CoroutineDispatcher,
    private val log: SshLogger,
) : Transport {
    private val input: InputStream = socket.getInputStream()
    private val output = socket.getOutputStream()
    private var bannerFound = false
    private var replay = ByteArray(0)
    private var replayPos = 0

    @Volatile
    private var closed = false

    override val isConnected: Boolean get() = !closed && !socket.isClosed

    override val remoteAddress: InetSocketAddress? get() = socket.remoteSocketAddress as? InetSocketAddress

    override suspend fun read(count: Int): ByteArray = withContext(dispatcher) {
        try {
            if (!bannerFound) {
                skipToBanner()
                bannerFound = true
            }
            val out = ByteArray(count)
            var off = 0
            while (off < count) {
                if (replayPos < replay.size) {
                    val n = minOf(replay.size - replayPos, count - off)
                    System.arraycopy(replay, replayPos, out, off, n)
                    replayPos += n
                    off += n
                    continue
                }
                val n = input.read(out, off, count - off)
                if (n < 0) throw TransportException("Connection closed by the SSH server")
                off += n
            }
            out
        } catch (e: SshTunnelException) {
            throw e
        } catch (e: TransportException) {
            throw e
        } catch (e: IOException) {
            throw TransportException("Read failed: ${e.message}", e)
        }
    }

    override suspend fun write(data: ByteArray) {
        withContext(dispatcher) {
            try {
                output.write(data)
                output.flush()
            } catch (e: IOException) {
                throw TransportException("Write failed: ${e.message}", e)
            }
        }
    }

    override suspend fun close() {
        closeNow()
    }

    /** Closes the socket at once; safe from any thread and repeatable. */
    fun closeNow() {
        closed = true
        SshConnector.closeQuietly(socket)
    }

    private fun skipToBanner() {
        val previous = socket.soTimeout
        socket.soTimeout = SshConnector.REPLY_TIMEOUT_MS
        val skipped = ArrayList<String>()
        var total = 0
        try {
            val line = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) {
                    throw SshTunnelException(SshFailure.NO_SSH_REPLY, describe("connection closed before the SSH greeting", skipped))
                }
                if (++total > 64 * 1024) {
                    throw SshTunnelException(SshFailure.NO_SSH_REPLY, describe("no SSH greeting in the first 64 KB", skipped))
                }
                line.write(b)
                if (b != '\n'.code) continue
                val bytes = line.toByteArray()
                line.reset()
                val text = String(bytes, Charsets.ISO_8859_1)
                val at = text.indexOf("SSH-")
                if (at >= 0) {
                    replay = bytes.copyOfRange(at, bytes.size)
                    replayPos = 0
                    if (skipped.isNotEmpty()) log("SSH: skipped before greeting: ${skipped.joinToString(" | ")}", null)
                    return
                }
                val shown = text.trim()
                if (shown.isNotEmpty() && skipped.size < 3) skipped.add(shown.take(80))
            }
        } catch (e: SocketTimeoutException) {
            throw SshTunnelException(SshFailure.NO_SSH_REPLY, describe("server did not answer", skipped), e)
        } finally {
            if (!socket.isClosed) socket.soTimeout = previous
        }
    }

    private fun describe(what: String, skipped: List<String>): String =
        if (skipped.isEmpty()) what else "$what; got: ${skipped.joinToString(" | ")}"
}
