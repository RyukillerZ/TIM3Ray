package com.v2ray.ang.core.ssh

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.Security
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Runs the real tunnel against real servers started by start-servers.sh (CI: SSH_TEST=1).
 * Each test drives it the way Xray does: SOCKS5 with username/password, CONNECT or UDP ASSOCIATE.
 */
@EnabledIfEnvironmentVariable(named = "SSH_TEST", matches = "1")
class SshEngineIntegrationTest {

    private val user = "tim3test"
    private val pass = "Tim3-Pass-123"
    private val wsPayload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"
    private val proxyLog = File("/tmp/ssh-test/proxy.log")
    private val tunnels = ArrayList<SshTunnel>()
    private val log: SshLogger = { m, e -> println("  [engine] $m" + (e?.let { " ($it)" } ?: "")) }

    @AfterEach
    fun stopAll() {
        tunnels.forEach { it.stop() }
        tunnels.clear()
    }

    private class Result(
        val connected: CompletableFuture<Unit>,
        val failed: CompletableFuture<SshTunnelException>,
        val udpgwMissing: CompletableFuture<Int> = CompletableFuture(),
    )

    private val results = HashMap<SshTunnel, Result>()

    private fun start(settings: SshSettings): Pair<SshTunnel, Result> {
        val r = Result(CompletableFuture(), CompletableFuture())
        val t = SshTunnel(settings, log, object : SshTunnel.Listener {
            override fun onConnected() {
                r.connected.complete(Unit)
            }

            override fun onFirstConnectFailed(error: SshTunnelException) {
                r.failed.complete(error)
            }

            override fun onUdpgwMissing(port: Int) {
                r.udpgwMissing.complete(port)
            }
        })
        results[t] = r
        tunnels += t
        t.start()
        return t to r
    }

    private fun startOk(settings: SshSettings): SshTunnel {
        val (t, r) = start(settings)
        val first = CompletableFuture.anyOf(r.connected, r.failed).get(60, TimeUnit.SECONDS)
        if (first is SshTunnelException) throw AssertionError("login failed: ${first.message}", first)
        return t
    }

    private fun startFail(settings: SshSettings): SshTunnelException {
        val (_, r) = start(settings)
        val first = CompletableFuture.anyOf(r.connected, r.failed).get(90, TimeUnit.SECONDS)
        assertTrue(first is SshTunnelException, "expected a login failure")
        return first as SshTunnelException
    }

    // ── a minimal SOCKS5 client, like Xray's outbound ──────────────────────────

    private fun socksHandshake(t: SshTunnel, password: String = t.socksPass): Pair<Socket, DataInputStream>? {
        val s = Socket("127.0.0.1", t.localPort)
        s.soTimeout = 60_000
        val o = s.getOutputStream()
        val i = DataInputStream(s.getInputStream())
        o.write(byteArrayOf(5, 1, 2))
        assertEquals(5, i.read())
        assertEquals(2, i.read())
        val u = t.socksUser.toByteArray()
        val p = password.toByteArray()
        o.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
        assertEquals(1, i.read())
        if (i.read() != 0) {
            s.close()
            return null
        }
        return s to i
    }

    private fun socksConnect(t: SshTunnel, host: String, port: Int): Socket {
        val (s, i) = socksHandshake(t)!!
        val h = host.toByteArray()
        s.getOutputStream().write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte()))
        val reply = ByteArray(10)
        i.readFully(reply)
        assertEquals(0, reply[1].toInt(), "SOCKS CONNECT reply")
        return s
    }

    /** SOCKS CONNECT that returns the reply code instead of asserting success. */
    private fun socksConnectReply(t: SshTunnel, host: String, port: Int): Int {
        val (s, i) = socksHandshake(t)!!
        s.use {
            val h = host.toByteArray()
            s.getOutputStream().write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte()))
            val reply = ByteArray(10)
            i.readFully(reply)
            return reply[1].toInt()
        }
    }

    /** UDP ASSOCIATE: the control connection (keep it open) and the relay port. */
    private fun udpAssociate(t: SshTunnel): Pair<Socket, Int> {
        val (control, i) = socksHandshake(t)!!
        control.getOutputStream().write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
        val reply = ByteArray(10)
        i.readFully(reply)
        assertEquals(0, reply[1].toInt(), "UDP ASSOCIATE reply")
        return control to (((reply[8].toInt() and 0xFF) shl 8) or (reply[9].toInt() and 0xFF))
    }

    /** A DNS query for [name] (type A) with id 0xbeef. */
    private fun dnsQuery(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0xbe.toByte(), 0xef.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        name.split('.').forEach { label ->
            out.write(label.length)
            out.write(label.toByteArray())
        }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    /** Sends [query] through the relay to [server]:53 and returns the DNS answer (null on timeout). */
    private fun dnsThroughRelay(relayPort: Int, server: String, query: ByteArray, timeoutMs: Int = 20_000): ByteArray? {
        DatagramSocket().use { udp ->
            udp.soTimeout = timeoutMs
            val out = Socks5.udpPacket(InetAddress.getByName(server), 53, query)
            udp.send(DatagramPacket(out, out.size, InetSocketAddress("127.0.0.1", relayPort)))
            val buf = ByteArray(4096)
            val p = DatagramPacket(buf, buf.size)
            return try {
                udp.receive(p)
                val parsed = Socks5.parseUdp(buf, p.length)!!
                assertEquals(53, parsed.target.port)
                assertEquals(server, parsed.target.address?.hostAddress)
                buf.copyOfRange(parsed.dataOffset, p.length)
            } catch (_: java.net.SocketTimeoutException) {
                null
            }
        }
    }

    private fun assertDnsAnswer(answer: ByteArray?) {
        assertTrue(answer != null, "no DNS answer")
        answer!!
        assertEquals(0xbeef, DnsTcpCodec.id(answer), "the app's own transaction id comes back")
        assertTrue((answer[2].toInt() and 0x80) != 0, "QR bit: a response")
        val answers = ((answer[6].toInt() and 0xFF) shl 8) or (answer[7].toInt() and 0xFF)
        assertTrue(answers > 0, "at least one answer record (rcode=${answer[3].toInt() and 0x0F})")
    }

    private fun httpGet(t: SshTunnel, path: String): ByteArray = httpBody(sendGet(t, path))

    private fun sendGet(t: SshTunnel, path: String): Socket {
        val s = socksConnect(t, "127.0.0.1", 18080)
        s.getOutputStream().write("GET $path HTTP/1.0\r\nHost: 127.0.0.1\r\n\r\n".toByteArray())
        return s
    }

    private fun httpBody(s: Socket): ByteArray {
        val all = s.getInputStream().readBytes()
        s.close()
        val text = String(all, Charsets.ISO_8859_1)
        val split = text.indexOf("\r\n\r\n")
        assertTrue(split > 0 && text.startsWith("HTTP/1.0 200"), "HTTP reply: ${text.take(80)}")
        return all.copyOfRange(split + 4, all.size)
    }

    private fun assertSmall(t: SshTunnel) = assertEquals("tim3-ssh-ok\n", String(httpGet(t, "/small")))

    private fun direct(port: Int = 2299) = SshSettings("127.0.0.1", port, user, pass)

    companion object {
        /** systemd-resolved's stub on the Ubuntu runner; answers DNS over TCP too. */
        const val DNS_SERVER = "127.0.0.53"
    }

    // ── tests ──────────────────────────────────────────────────────────────────

    @Test
    fun directLogin_carriesHttp() {
        assertSmall(startOk(direct()))
    }

    /**
     * Android has no platform Ed25519 that takes sshlib's keys (the emulator login failed with "No
     * installed provider supports this key"). Without SunEC this JVM is the same: no Ed25519 and no
     * X25519 of its own, so the ed25519 host key must go through Ed25519Jca and X25519 through
     * sshlib's Tink fallback, as on older phones.
     */
    @Test
    fun androidLikeCrypto_ed25519HostKey_withoutPlatformEdDsa() {
        val sunEc = Security.getProvider("SunEC") ?: throw AssertionError("no SunEC on this JVM")
        val position = Security.getProviders().indexOf(sunEc) + 1
        val seen = StringBuffer()
        Security.removeProvider("SunEC")
        try {
            val settings = direct()
            val (t, r) = run {
                val res = Result(CompletableFuture(), CompletableFuture())
                val tunnel = SshTunnel(settings, { m, e -> seen.append(m).append('\n'); log(m, e) }, object : SshTunnel.Listener {
                    override fun onConnected() {
                        res.connected.complete(Unit)
                    }

                    override fun onFirstConnectFailed(error: SshTunnelException) {
                        res.failed.complete(error)
                    }
                })
                tunnels += tunnel
                tunnel.start()
                tunnel to res
            }
            val first = CompletableFuture.anyOf(r.connected, r.failed).get(60, TimeUnit.SECONDS)
            if (first is SshTunnelException) throw AssertionError("login failed: ${first.message}", first)
            assertTrue(seen.contains("server key ssh-ed25519"), "expected an ed25519 host key, saw:\n$seen")
            assertSmall(t)
        } finally {
            Security.insertProviderAt(sunEc, position)
        }
    }

    @Test
    fun bigDownload_isIntact_andAPausedStreamDoesNotBlockOthers() {
        val t = startOk(direct())
        val paused = sendGet(t, "/big") // not read yet: its SSH window fills and stops
        Thread.sleep(3_000)
        val started = System.currentTimeMillis()
        assertSmall(t)
        val tookMs = System.currentTimeMillis() - started
        println("  small fetch while a 20 MiB stream is paused: $tookMs ms")
        assertTrue(tookMs < 10_000, "other connections must not wait for the paused one")
        val body = httpBody(paused)
        val expected = ByteArray(20 * 1024 * 1024) { (it % 251).toByte() }
        assertEquals(expected.size, body.size)
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(expected), MessageDigest.getInstance("SHA-256").digest(body))
    }

    @Test
    fun websocketPayload_direct() {
        val before = proxyLog.takeIf { it.exists() }?.readText()?.length ?: 0
        assertSmall(startOk(SshSettings("127.0.0.1", 18880, user, pass, payload = wsPayload)))
        val seen = proxyLog.readText().substring(before)
        assertTrue(seen.contains("Host: 127.0.0.1\\r\\nUpgrade: websocket"), "payload placeholders expanded: $seen")
    }

    @Test
    fun splitPayload_twoRequests_twoReplies() {
        val payload = "GET http://bug.example/ HTTP/1.1[crlf]Host: bug.example[crlf][crlf][split]$wsPayload"
        val before = proxyLog.takeIf { it.exists() }?.readText()?.length ?: 0
        assertSmall(startOk(SshSettings("127.0.0.1", 18880, user, pass, payload = payload)))
        val seen = proxyLog.readText().substring(before)
        assertTrue(seen.contains("Host: bug.example") && seen.contains("Upgrade: websocket"), seen)
    }

    @Test
    fun httpProxy_defaultConnectPayload() {
        assertSmall(startOk(direct().copy(proxyHost = "127.0.0.1", proxyPort = 18880)))
    }

    @Test
    fun tlsWithSni_thenWebsocketPayload() {
        val before = proxyLog.takeIf { it.exists() }?.readText()?.length ?: 0
        assertSmall(
            startOk(
                SshSettings("127.0.0.1", 18443, user, pass, payload = wsPayload, tls = SshTlsMode.BEFORE_PAYLOAD, sni = "bug.example.com"),
            ),
        )
        assertTrue(proxyLog.readText().substring(before).contains("\"name\": \"bug.example.com\""), "SNI sent")
    }

    @Test
    fun tlsOnly_stunnelStyle() {
        assertSmall(startOk(SshSettings("127.0.0.1", 18444, user, pass, tls = SshTlsMode.BEFORE_PAYLOAD, sni = "sni.example.org")))
    }

    @Test
    fun connectThroughProxy_thenTls() {
        assertSmall(
            startOk(SshSettings("127.0.0.1", 18444, user, pass, proxyHost = "127.0.0.1", proxyPort = 18880, tls = SshTlsMode.AFTER_PAYLOAD)),
        )
    }

    @Test
    fun keyboardInteractiveOnlyServer() {
        assertSmall(startOk(direct(2298)))
    }

    @Test
    fun dropbearServer() {
        assertSmall(startOk(direct(2297)))
    }

    @Test
    fun udp_throughUdpgw() {
        val t = startOk(direct().copy(udpgwPort = 7300))
        val (control, i) = socksHandshake(t)!!
        control.getOutputStream().write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
        val reply = ByteArray(10)
        i.readFully(reply)
        assertEquals(0, reply[1].toInt(), "UDP ASSOCIATE reply")
        val relayPort = ((reply[8].toInt() and 0xFF) shl 8) or (reply[9].toInt() and 0xFF)
        DatagramSocket().use { udp ->
            udp.soTimeout = 20_000
            for (n in 1..3) {
                val msg = "ping-$n".toByteArray()
                val out = Socks5.udpPacket(InetAddress.getByName("127.0.0.1"), 19999, msg)
                udp.send(DatagramPacket(out, out.size, InetSocketAddress("127.0.0.1", relayPort)))
                val buf = ByteArray(2048)
                val p = DatagramPacket(buf, buf.size)
                udp.receive(p)
                val parsed = Socks5.parseUdp(buf, p.length)!!
                assertEquals(19999, parsed.target.port)
                assertEquals("echo:ping-$n", String(buf, parsed.dataOffset, p.length - parsed.dataOffset))
            }
        }
        control.close()
    }

    /** 1.0.1 bug: with UDPGW blank, apps' DNS (UDP) failed, so YouTube/Shopee/anime apps never loaded. */
    @Test
    fun udpgwOff_dnsStillResolvesOverTcp_otherUdpIsDropped() {
        val t = startOk(direct().copy(udpgwPort = 0))
        val (control, relayPort) = udpAssociate(t)
        control.use {
            for (n in 1..3) assertDnsAnswer(dnsThroughRelay(relayPort, DNS_SERVER, dnsQuery("example.org")))
            DatagramSocket().use { udp ->
                udp.soTimeout = 3_000
                val out = Socks5.udpPacket(InetAddress.getByName("127.0.0.1"), 19999, "ping".toByteArray())
                udp.send(DatagramPacket(out, out.size, InetSocketAddress("127.0.0.1", relayPort)))
                val got = try {
                    udp.receive(DatagramPacket(ByteArray(64), 64))
                    true
                } catch (_: java.net.SocketTimeoutException) {
                    false
                }
                assertTrue(!got, "non-DNS UDP must not get through without udpgw")
            }
        }
        assertSmall(t)
    }

    /** UDPGW port set (the 7300 default) but nothing runs there: the user is told, DNS still works. */
    @Test
    fun missingUdpgw_isReported_andDnsStillWorks() {
        val t = startOk(direct().copy(udpgwPort = 7399))
        assertEquals(7399, results[t]!!.udpgwMissing.get(20, TimeUnit.SECONDS))
        val (control, relayPort) = udpAssociate(t)
        control.use { assertDnsAnswer(dnsThroughRelay(relayPort, DNS_SERVER, dnsQuery("example.org"))) }
    }

    @Test
    fun presentUdpgw_isNotReported_andCarriesDns() {
        val t = startOk(direct().copy(udpgwPort = 7300))
        Thread.sleep(3_000)
        assertTrue(!results[t]!!.udpgwMissing.isDone, "udpgw 7300 runs on the test server")
        val (control, relayPort) = udpAssociate(t)
        control.use { assertDnsAnswer(dnsThroughRelay(relayPort, DNS_SERVER, dnsQuery("example.org"))) }
    }

    /**
     * A destination the server cannot reach in 15 s fails alone ("host unreachable") after the
     * session answered a liveness check; the session and its other connections carry on.
     * (1.0.1 meant to drop the session here, but sshlib swallows the timeout's cancellation, so
     * it answered "refused" and never checked the session.)
     */
    @Test
    fun slowDestination_failsAlone_openSsh() = slowDestinationFailsAlone(2299)

    /** dropbear has no ping@openssh.com: the liveness check falls back to a channel request. */
    @Test
    fun slowDestination_failsAlone_dropbear() = slowDestinationFailsAlone(2297)

    private fun slowDestinationFailsAlone(sshPort: Int) {
        val t = startOk(direct(sshPort))
        val big = sendGet(t, "/big")
        val bigIn = big.getInputStream()
        val head = ByteArray(1 shl 20)
        var got = 0
        while (got < head.size) {
            val n = bigIn.read(head, got, head.size - got)
            assertTrue(n > 0, "big download started")
            got += n
        }
        val hang = CompletableFuture.supplyAsync { socksConnectReply(t, "127.0.0.1", 18092) }
        Thread.sleep(3_000)
        assertSmall(t) // other connections keep working while one hangs
        val code = hang.get(40, TimeUnit.SECONDS)
        assertEquals(Socks5.REPLY_HOST_UNREACHABLE, code)
        // The session survived: the download that was already running finishes intact.
        val rest = bigIn.readBytes()
        big.close()
        val total = got + rest.size
        assertTrue(total > 20 * 1024 * 1024, "big download completed after the hang, got $total bytes")
        assertSmall(t)
    }

    @Test
    fun wrongPassword_reportsAuthFailed() {
        assertEquals(SshFailure.AUTH_FAILED, startFail(direct().copy(password = "wrong")).failure)
    }

    // ── private keys and the pinned server key (1.0.6) ─────────────────────────

    private fun keyText(name: String) = File("/tmp/ssh-test/$name").readText()

    private fun byKey(name: String, port: Int = 2299, passphrase: String = "") =
        SshSettings("127.0.0.1", port, user, "", privateKey = keyText(name), keyPassphrase = passphrase)

    @Test
    fun privateKeys_ofEveryFormat_logInWithoutAPassword() {
        listOf("ck_ed25519", "ck_rsa", "ck_rsa_pem", "ck_ecdsa").forEach { name ->
            println("  key: $name")
            assertSmall(startOk(byKey(name)))
        }
    }

    @Test
    fun privateKey_worksOnDropbearToo() {
        assertSmall(startOk(byKey("ck_ed25519", port = 2297)))
    }

    @Test
    fun privateKey_pastedOnOneLine_stillWorks() {
        assertSmall(startOk(byKey("ck_ed25519").copy(privateKey = keyText("ck_ed25519").replace("\n", " "))))
    }

    @Test
    fun encryptedKey_needsItsPassphrase() {
        assertSmall(startOk(byKey("ck_ed25519_pass", passphrase = "Key-Pass-1")))
        val wrong = startFail(byKey("ck_ed25519_pass", passphrase = "nope"))
        assertEquals(SshFailure.AUTH_FAILED, wrong.failure)
        assertTrue(wrong.detail.contains("private key could not be used"), wrong.detail)
    }

    @Test
    fun unknownKey_isRefused_butAPasswordBesideItStillLogsIn() {
        val e = startFail(byKey("ck_stranger"))
        assertEquals(SshFailure.AUTH_FAILED, e.failure)
        assertTrue(e.detail.contains("refused the private key"), e.detail)
        assertSmall(startOk(byKey("ck_stranger").copy(password = pass)))
    }

    @Test
    fun androidLikeCrypto_ed25519ClientKey_withoutPlatformEdDsa() {
        val sunEc = Security.getProvider("SunEC") ?: throw AssertionError("no SunEC on this JVM")
        val position = Security.getProviders().indexOf(sunEc) + 1
        Security.removeProvider("SunEC")
        try {
            assertSmall(startOk(byKey("ck_ed25519")))
        } finally {
            Security.insertProviderAt(sunEc, position)
        }
    }

    @Test
    fun pinnedServerKey_acceptsTheRightServer_andOnlyThat() {
        val line = ProcessBuilder("ssh-keygen", "-lf", "/tmp/ssh-test/hk_ed25519.pub").start().inputStream.bufferedReader().readText()
        println("  ssh-keygen: ${line.trim()}")
        assertSmall(startOk(direct().copy(hostKey = line)))
        val other = SshHostKey.fingerprint("some other server".toByteArray())
        val e = startFail(direct().copy(hostKey = other))
        assertEquals(SshFailure.HANDSHAKE_FAILED, e.failure)
        val actual = SshHostKey.normalize(line)!!
        assertTrue(e.detail.contains(actual), "the message names the key that was seen: ${e.detail}")
    }

    @Test
    fun closedPort_reportsConnectFailed() {
        assertEquals(SshFailure.CONNECT_FAILED, startFail(direct(2290)).failure)
    }

    @Test
    fun notAnSshServer_reportsNoSshReply_withWhatItSaid() {
        val e = startFail(SshSettings("127.0.0.1", 18080, user, pass, payload = "GET /small HTTP/1.0[crlf][crlf]"))
        assertEquals(SshFailure.NO_SSH_REPLY, e.failure)
        assertTrue(e.detail.contains("HTTP/1.0 200"), e.detail)
    }

    @Test
    fun socksWrongPassword_isRefused() {
        val t = startOk(direct())
        assertEquals(null, socksHandshake(t, "not-it"))
    }

    @Test
    fun reconnects_afterTheServerDropsTheSession() {
        val t = startOk(direct())
        assertSmall(t)
        val kill = ProcessBuilder("sudo", "pkill", "-f", "sshd: $user").inheritIO().start()
        kill.waitFor(10, TimeUnit.SECONDS)
        Thread.sleep(2_000)
        assertSmall(t)
    }

    @Test
    fun probe_measuresGoodAndFailsBad() = runBlocking {
        val good = SshProbe.measure(direct(), "127.0.0.1", 18080, log)
        println("  probe: $good ms")
        assertTrue(good > 0)
        assertEquals(-1L, SshProbe.measure(direct().copy(password = "wrong"), "127.0.0.1", 18080, log))
    }

    @Test
    fun stop_isRepeatable_andFreesThePort() {
        val t = startOk(direct())
        val port = t.localPort
        t.stop()
        t.stop()
        Thread.sleep(500)
        val refused = runCatching { Socket("127.0.0.1", port).close() }.isFailure
        assertTrue(refused, "SOCKS port closed after stop")
    }
}
