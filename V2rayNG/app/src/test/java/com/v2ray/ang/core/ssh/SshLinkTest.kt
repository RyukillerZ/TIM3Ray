package com.v2ray.ang.core.ssh

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshLinkTest {

    @Test
    fun fullLink_roundTrips_withSpecialCharacters() {
        val s = SshSettings(
            host = "sg1.example.net", port = 443, username = "user@shop", password = "p:a#s&s w+rd/%",
            proxyHost = "104.18.20.212", proxyPort = 80,
            payload = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf][crlf][split]x=1&y=2",
            tls = SshTlsMode.BEFORE_PAYLOAD, sni = "bug.example.com", udpgwPort = 7300,
        )
        val link = SshLink.format(s, "SG 1 (30 hari)")
        assertTrue(link.startsWith("ssh://"))
        val back = SshLink.parse(link)!!
        assertEquals(s, back.settings)
        assertEquals("SG 1 (30 hari)", back.remarks)
    }

    @Test
    fun minimalLink_andIpv6() {
        val p = SshLink.parse("ssh://u:p@1.2.3.4:22")!!
        // No udpgw in the link: the default port (since 1.0.2).
        assertEquals(SshSettings("1.2.3.4", 22, "u", "p", udpgwPort = SshSettings.DEFAULT_UDPGW_PORT), p.settings)
        assertEquals("", p.remarks)

        val v6 = SshSettings("2001:db8::5", 2222, "u", "p", proxyHost = "2001:db8::9", proxyPort = 8080)
        assertEquals(v6, SshLink.parse(SshLink.format(v6, "x"))!!.settings)
    }

    @Test
    fun badLinks_areRejected_badOptionalValuesIgnored() {
        assertNull(SshLink.parse("vless://u:p@h:1"))
        assertNull(SshLink.parse("ssh://h:22"))
        assertNull(SshLink.parse("ssh://u:p@h"))
        assertNull(SshLink.parse("ssh://u:p@h:0"))
        assertNull(SshLink.parse("ssh://up@h:22"))
        val p = SshLink.parse("ssh://u:p@h:22?udpgw=99999&tls=weird&proxy=nope#n")!!
        assertEquals(SshSettings.DEFAULT_UDPGW_PORT, p.settings.udpgwPort)
        assertEquals(SshTlsMode.OFF, p.settings.tls)
        assertEquals(false, p.settings.hasProxy)
    }

    @Test
    fun udpgw_defaultIs7300_zeroIsOff_otherPortsKept() {
        val off = SshSettings("h", 22, "u", "p", udpgwPort = 0)
        val offLink = SshLink.format(off, "n")
        assertTrue(offLink.contains("udpgw=0"))
        assertEquals(0, SshLink.parse(offLink)!!.settings.udpgwPort)

        val default = SshSettings("h", 22, "u", "p", udpgwPort = 7300)
        val defaultLink = SshLink.format(default, "n")
        assertEquals(false, defaultLink.contains("udpgw"))
        assertEquals(7300, SshLink.parse(defaultLink)!!.settings.udpgwPort)

        assertEquals(7200, SshLink.parse("ssh://u:p@h:22?udpgw=7200")!!.settings.udpgwPort)
        // A 1.0.1 link written without udpgw now gets the default port.
        assertEquals(7300, SshLink.parse("ssh://u:p@h:22?tls=tls#old")!!.settings.udpgwPort)
    }

    @Test
    fun accountText_inTheUsualSellerFormats() {
        assertEquals(listOf("sg.example.com", "80", "user1", "pass1"), SshLink.parseAccountText("sg.example.com:80@user1:pass1"))
        assertEquals(listOf("sg.example.com", "443", "user1", "pass1"), SshLink.parseAccountText("user1:pass1@sg.example.com:443"))
        assertEquals(listOf("1.2.3.4", "22", "user1", "p:w"), SshLink.parseAccountText("1.2.3.4:22:user1:p:w"))
        // A numeric password: the host:port@user:pass reading wins.
        assertEquals(listOf("h", "80", "u", "1234"), SshLink.parseAccountText(" h:80@u:1234 "))
        assertNull(SshLink.parseAccountText("just some text"))
        assertNull(SshLink.parseAccountText("a:b@c:d"))
    }

    @Test
    fun privateKeyAndPinnedServerKey_roundTrip_andOldLinksHaveNone() {
        val key = "-----BEGIN OPENSSH PRIVATE KEY-----\n" + "Ab+/".repeat(20).chunked(70).joinToString("\n") + "\n-----END OPENSSH PRIVATE KEY-----\n"
        val s = SshSettings("h", 22, "u", "", udpgwPort = 7300, privateKey = key, keyPassphrase = "p&#1 x", hostKey = "SHA256:abc+/")
        val link = SshLink.format(s, "k")
        assertEquals(false, link.contains('\n'))
        assertEquals(s, SshLink.parse(link)!!.settings)

        val old = SshLink.parse("ssh://u:p@h:22#old")!!.settings
        assertEquals(false, old.hasPrivateKey)
        assertEquals("", old.hostKey)
        assertEquals("ssh://u:p@h:22#old", SshLink.format(old, "old"))
    }

    @Test
    fun settingsText_neverShowsSecrets() {
        val text = SshSettings("h", 22, "u", "hunter2", privateKey = "SECRETKEY", keyPassphrase = "SECRETPASS").toString()
        listOf("hunter2", "SECRETKEY", "SECRETPASS").forEach { assertEquals(false, text.contains(it)) }
    }
}
