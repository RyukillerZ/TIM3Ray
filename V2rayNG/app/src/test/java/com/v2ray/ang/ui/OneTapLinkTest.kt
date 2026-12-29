package com.v2ray.ang.ui

import com.v2ray.ang.core.ssh.SshLink
import com.v2ray.ang.core.ssh.SshSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.URLDecoder
import java.net.URLEncoder

class OneTapLinkTest {

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** What Uri.getQueryParameter does before the app sees the parameter. */
    private fun android(s: String) = URLDecoder.decode(s, "UTF-8")

    @Test
    fun linkEncodedOnce_arrivesExactly_withPlusAndPercentInIt() {
        val settings = SshSettings("h", 22, "u", "a+b%2B c&d", payload = "GET /?x=1+1 HTTP/1.1[crlf]", udpgwPort = 7300)
        val link = SshLink.format(settings, "my + account")
        val text = OneTapLink.configText(android(enc(link)))
        assertEquals(link, text)
        assertEquals(settings, SshLink.parse(text)!!.settings)
    }

    @Test
    fun linkEncodedTwice_stillWorks() {
        val link = "vless://id@host:80?path=%2Fws&type=ws#name"
        assertEquals(link, OneTapLink.configText(android(enc(enc(link)))))
    }

    @Test
    fun vlessLink_isTheSameAsPastingIt() {
        val link = "vless://id@host:80?path=%2Fxvlessntls&security=none&host=my.tim3.org&type=ws#smoke%20ws"
        assertEquals(link, OneTapLink.configText(android(enc(link))))
    }

    @Test
    fun otherText_isDecodedAsBefore_andBrokenEscapesDoNotCrash() {
        assertEquals("a b", OneTapLink.configText("a%20b"))
        assertEquals("100%", OneTapLink.configText("100%"))
    }
}
