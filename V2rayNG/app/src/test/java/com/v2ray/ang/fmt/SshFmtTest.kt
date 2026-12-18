package com.v2ray.ang.fmt

import com.v2ray.ang.core.ssh.SshLink
import com.v2ray.ang.core.ssh.SshSettings
import com.v2ray.ang.core.ssh.SshTlsMode
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SshFmtTest {

    private val full = SshSettings(
        host = "sg1.example.net", port = 443, username = "user", password = "p:a#ss",
        proxyHost = "104.18.20.212", proxyPort = 80, payload = "GET / HTTP/1.1[crlf][crlf]",
        tls = SshTlsMode.AFTER_PAYLOAD, sni = "bug.example.com", udpgwPort = 7300,
    )

    @Test
    fun profile_roundTripsSettings_andLink() {
        val profile = SshFmt.fromSettings(full, "SG 1")
        assertEquals(EConfigType.SSH, profile.configType)
        assertEquals(full, SshFmt.toSettings(profile))

        val parsed = SshFmt.parse(SshLink.SCHEME + SshFmt.toUri(profile))!!
        assertEquals("SG 1", parsed.remarks)
        assertEquals(full, SshFmt.toSettings(parsed))
    }

    @Test
    fun minimalProfile_storesNullForUnusedOptions() {
        val p = SshFmt.fromSettings(SshSettings("h", 22, "u", "p"), "h")
        assertNull(p.sshPayload)
        assertNull(p.sshProxy)
        assertNull(p.sshTls)
        assertNull(p.sshSni)
        assertEquals(0, p.sshUdpgw) // SshSettings' own default is UDP off, stored as 0
        assertEquals(SshSettings("h", 22, "u", "p"), SshFmt.toSettings(p))
    }

    /** Regression: a profile as 1.0.1 stored it (blank UDPGW field = no sshUdpgw key). */
    @Test
    fun profileSavedBy101_withoutUdpgw_readsAsDefaultPort() {
        val stored101 = """{"configVersion":4,"configType":"SSH","subscriptionId":"","remarks":"SG",""" +
            """"server":"sg.example.net","serverPort":"443","username":"u","password":"p","sshTls":"tls"}"""
        val profile = JsonUtil.fromJson(stored101, ProfileItem::class.java)!!
        assertNull(profile.sshUdpgw)
        val settings = SshFmt.toSettings(profile)!!
        assertEquals(SshSettings.DEFAULT_UDPGW_PORT, settings.udpgwPort)
        assertEquals(SshTlsMode.BEFORE_PAYLOAD, settings.tls)

        val with7200 = JsonUtil.fromJson(stored101.replace("}", ""","sshUdpgw":7200}"""), ProfileItem::class.java)!!
        assertEquals(7200, SshFmt.toSettings(with7200)!!.udpgwPort)
    }

    @Test
    fun ipv6Proxy_keepsItsHost() {
        val s = full.copy(proxyHost = "2001:db8::1", proxyPort = 8080)
        assertEquals(s, SshFmt.toSettings(SshFmt.fromSettings(s, "v6")))
    }

    @Test
    fun incompleteOrOtherProfiles_giveNoSettings() {
        assertNull(SshFmt.toSettings(ProfileItem.create(EConfigType.VLESS).apply { server = "h"; serverPort = "443" }))
        assertNull(SshFmt.toSettings(ProfileItem.create(EConfigType.SSH).apply { server = ""; serverPort = "22" }))
        assertNull(SshFmt.toSettings(ProfileItem.create(EConfigType.SSH).apply { server = "h"; serverPort = "70000" }))
        assertNull(SshFmt.parse("vless://abc@h:443"))
    }
}
