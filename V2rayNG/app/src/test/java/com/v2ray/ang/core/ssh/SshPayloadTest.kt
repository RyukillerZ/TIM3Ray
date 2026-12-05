package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshPayloadTest {

    @Test
    fun empty_givesNoFragments() {
        assertTrue(SshPayload.expand("", "h", 22).isEmpty())
    }

    @Test
    fun websocketPayload_expandsHostAndCrlf_inOnePiece() {
        val f = SshPayload.expand("GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf]", "sg1.example.net", 80)
        assertEquals(1, f.size)
        assertEquals("GET / HTTP/1.1\r\nHost: sg1.example.net\r\nUpgrade: websocket\r\n\r\n", f[0].text)
        assertEquals(0L, f[0].delayBeforeMs)
    }

    @Test
    fun split_sendsPiecesSeparately_delaySplitWaits_emptyPiecesDropped() {
        val f = SshPayload.expand(
            "GET http://bug.com/ HTTP/1.1[crlf]Host: bug.com[crlf][crlf][split]CONNECT [host_port] [protocol][crlf][crlf][delay_split][split]",
            "1.2.3.4", 443,
        )
        assertEquals(2, f.size)
        assertEquals("GET http://bug.com/ HTTP/1.1\r\nHost: bug.com\r\n\r\n", f[0].text)
        assertEquals("CONNECT 1.2.3.4:443 HTTP/1.1\r\n\r\n", f[1].text)
        assertEquals(0L, f[1].delayBeforeMs)

        val d = SshPayload.expand("A[delay_split]B[SPLIT]C[instant_split]D[split_delay]E", "h", 1)
        assertEquals(listOf("A", "B", "C", "D", "E"), d.map { it.text })
        assertEquals(listOf(0L, SshPayload.DELAY_SPLIT_MS, 0L, 0L, SshPayload.DELAY_SPLIT_MS), d.map { it.delayBeforeMs })
    }

    @Test
    fun allPlaceholders_andUnknownKeptAsWritten() {
        val text = SshPayload.replacePlaceholders(
            "[method] [ssh] [protocol][lf][cr][lfcr][raw][netData][port][UA][user_agent][other]",
            "h.example", 2222,
        )
        val ua = SshPayload.USER_AGENT
        assertEquals("CONNECT h.example:2222 HTTP/1.1\n\r\n\rCONNECT h.example:2222 HTTP/1.1CONNECT h.example:2222 HTTP/1.12222$ua$ua[other]", text)
    }

    @Test
    fun ipv6Host_getsBrackets() {
        assertEquals("[2001:db8::1]:22", SshPayload.hostPort("2001:db8::1", 22))
        assertEquals("CONNECT [2001:db8::1]:22 HTTP/1.1\r\n\r\n", SshPayload.expand(SshPayload.DEFAULT_PROXY_PAYLOAD, "2001:db8::1", 22)[0].text)
    }

    @Test
    fun settings_effectivePayloadAndSni_andPasswordNeverPrinted() {
        val direct = SshSettings("h", 22, "u", "secret-pass")
        assertEquals("", direct.effectivePayload())
        assertEquals("h", direct.effectiveSni())
        val viaProxy = direct.copy(proxyHost = "10.0.0.1", proxyPort = 8080)
        assertEquals(SshPayload.DEFAULT_PROXY_PAYLOAD, viaProxy.effectivePayload())
        assertEquals("custom", viaProxy.copy(payload = "custom").effectivePayload())
        assertEquals("bug.com", direct.copy(sni = " bug.com ").effectiveSni())
        assertTrue(!direct.toString().contains("secret-pass"))
        assertEquals(SshTlsMode.OFF, SshTlsMode.from(null))
        assertEquals(SshTlsMode.AFTER_PAYLOAD, SshTlsMode.from("payload-tls"))
    }
}
