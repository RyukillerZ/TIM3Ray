package com.v2ray.ang.ui.server

import com.v2ray.ang.core.ssh.SshTlsMode
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.SshFmt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshEditorFormTest {

    @Test
    fun emptyForm_flagsEveryRequiredField() {
        val e = SshEditorForm(port = "").errors()
        assertEquals(
            setOf(
                SshEditorForm.Field.REMARKS, SshEditorForm.Field.HOST, SshEditorForm.Field.PORT,
                SshEditorForm.Field.USERNAME, SshEditorForm.Field.PASSWORD,
            ),
            e,
        )
    }

    @Test
    fun badProxyAndUdpgw_areFlagged_emptyOnesAreNot() {
        val ok = SshEditorForm("r", "h", "22", "u", "p")
        assertTrue(ok.errors().isEmpty())
        assertEquals(setOf(SshEditorForm.Field.PROXY), ok.copy(proxy = "1.2.3.4").errors())
        assertEquals(setOf(SshEditorForm.Field.PROXY), ok.copy(proxy = ":80").errors())
        assertEquals(setOf(SshEditorForm.Field.UDPGW), ok.copy(udpgw = "0").errors())
    }

    @Test
    fun toProfile_keepsBaseIdentity_andTrims() {
        val base = ProfileItem.create(EConfigType.SSH).apply { subscriptionId = "sub1" }
        val p = SshEditorForm(
            remarks = " SG ", host = " h.example ", port = " 443 ", username = " u ", password = " p ",
            proxy = " 1.2.3.4 : 80 ", tls = SshTlsMode.BEFORE_PAYLOAD.value, sni = " s ", udpgw = "7300",
        ).toProfile(base)
        assertEquals("sub1", p.subscriptionId)
        assertEquals("SG", p.remarks)
        assertEquals("h.example", p.server)
        assertEquals("443", p.serverPort)
        assertEquals("u", p.username)
        assertEquals(" p ", p.password) // passwords are taken as typed
        assertEquals("1.2.3.4:80", p.sshProxy)
        assertEquals("tls", p.sshTls)
        assertEquals("s", p.sshSni)
        assertEquals(7300, p.sshUdpgw)
        assertNull(p.sshPayload)
        assertEquals(SshEditorForm.from(p).toProfile(base), p)
    }

    @Test
    fun fill_readsAccountTextAndLinks_andRejectsOtherText() {
        val a = SshEditorForm().fill("sg.example.net:80@user:pass")!!
        assertEquals("sg.example.net", a.host)
        assertEquals("80", a.port)
        assertEquals("user", a.username)
        assertEquals("pass", a.password)
        assertEquals("sg.example.net", a.remarks)

        val link = "ssh://" + SshFmt.toUri(
            SshEditorForm("Mine", "h", "22", "u", "p", udpgw = "7300").toProfile(ProfileItem.create(EConfigType.SSH))
        )
        val b = SshEditorForm(remarks = "old").fill(link)!!
        assertEquals("Mine", b.remarks)
        assertEquals("7300", b.udpgw)

        assertNull(SshEditorForm().fill("hello world"))
    }
}
