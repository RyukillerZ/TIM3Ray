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
        assertTrue(ok.copy(udpgw = "0").errors().isEmpty()) // 0 = UDP off
        assertEquals(setOf(SshEditorForm.Field.UDPGW), ok.copy(udpgw = "70000").errors())
        assertEquals(setOf(SshEditorForm.Field.UDPGW), ok.copy(udpgw = "-1").errors())
    }

    @Test
    fun toProfile_keepsBaseIdentity_andTrims() {
        val base = ProfileItem.create(EConfigType.SSH).apply { subscriptionId = "sub1" }
        val p = SshEditorForm(
            remarks = " SG ", host = " h.example ", port = " 443 ", username = " u ", password = " p ",
            proxy = " 1.2.3.4 : 80 ", tls = SshTlsMode.BEFORE_PAYLOAD.value, sni = " s ", udpgw = "7200",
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
        assertEquals(7200, p.sshUdpgw)
        assertNull(p.sshPayload)
        assertEquals(SshEditorForm.from(p).toProfile(base), p)
    }

    @Test
    fun udpgw_blankIsDefault_zeroIsOff() {
        val base = ProfileItem.create(EConfigType.SSH)
        val blank = SshEditorForm("r", "h", "22", "u", "p", udpgw = "").toProfile(base)
        assertNull(blank.sshUdpgw)
        assertEquals(7300, SshFmt.toSettings(blank)!!.udpgwPort)
        assertEquals(7300, SshFmt.toSettings(SshEditorForm("r", "h", "22", "u", "p", udpgw = "7300").toProfile(base))!!.udpgwPort)
        val off = SshEditorForm("r", "h", "22", "u", "p", udpgw = " 0 ").toProfile(base)
        assertEquals(0, off.sshUdpgw)
        assertEquals(0, SshFmt.toSettings(off)!!.udpgwPort)
        assertEquals("0", SshEditorForm.from(off).udpgw)
        assertEquals("", SshEditorForm.from(blank).udpgw)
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
        assertEquals("", b.udpgw) // 7300 is the default, shown as blank

        val off = SshEditorForm(remarks = "x").fill("ssh://u:p@h:22?udpgw=0")!!
        assertEquals("0", off.udpgw)

        assertNull(SshEditorForm().fill("hello world"))
    }

    private val key = "-----BEGIN OPENSSH PRIVATE KEY-----\n" + "Ab+/".repeat(20).chunked(70).joinToString("\n") + "\n-----END OPENSSH PRIVATE KEY-----\n"

    @Test
    fun privateKey_canReplaceThePassword() {
        val base = ProfileItem.create(EConfigType.SSH)
        assertEquals(setOf(SshEditorForm.Field.PASSWORD), SshEditorForm("r", "h", "22", "u", "").errors())
        val form = SshEditorForm("r", "h", "22", "u", "", privateKey = key.replace("\n", " "), keyPassphrase = "pp")
        assertEquals(emptySet<SshEditorForm.Field>(), form.errors())
        val p = form.toProfile(base)
        assertEquals(key, p.sshPrivateKey)
        assertEquals("pp", p.sshKeyPassphrase)
        assertEquals(key, SshFmt.toSettings(p)!!.privateKey)
        assertEquals(p, SshEditorForm.from(p).toProfile(base))
        assertEquals(key, SshEditorForm().fill("ssh://" + SshFmt.toUri(p))!!.privateKey)
    }

    @Test
    fun wrongKeyOrFingerprint_isReported_emptyOnesStoreNothing() {
        val base = ProfileItem.create(EConfigType.SSH)
        assertEquals(setOf(SshEditorForm.Field.PRIVATE_KEY), SshEditorForm("r", "h", "22", "u", "p", privateKey = "abc").errors())
        assertEquals(setOf(SshEditorForm.Field.HOST_KEY), SshEditorForm("r", "h", "22", "u", "p", hostKey = "abc").errors())
        val p = SshEditorForm("r", "h", "22", "u", "p", keyPassphrase = "left over").toProfile(base)
        assertNull(p.sshPrivateKey)
        assertNull(p.sshKeyPassphrase)
        assertNull(p.sshHostKey)
    }
}
