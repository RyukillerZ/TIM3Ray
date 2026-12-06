package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SshStartReportTest {

    @Test
    fun nonSshStart_reportsAtCoreStart_sshWaitsForLogin() {
        assertTrue(SshStartReport.successWhenCoreStarts(isReload = false, isSsh = false))
        assertFalse(SshStartReport.successWhenCoreStarts(isReload = false, isSsh = true))
        assertFalse(SshStartReport.successWhenCoreStarts(isReload = true, isSsh = false))
        assertFalse(SshStartReport.successWhenCoreStarts(isReload = true, isSsh = true))
        assertTrue(SshStartReport.successWhenLoggedIn(isReload = false))
        assertFalse(SshStartReport.successWhenLoggedIn(isReload = true))
    }

    @Test
    fun failedLogin_stopsOnlyAFirstStartThatIsStillWanted() {
        assertTrue(SshStartReport.failWhenLoginFails(isReload = false, serviceActive = true))
        assertFalse(SshStartReport.failWhenLoginFails(isReload = false, serviceActive = false))
        assertFalse(SshStartReport.failWhenLoginFails(isReload = true, serviceActive = true))
    }

    @Test
    fun runMode_names() {
        assertEquals("vpn", SshStartReport.runMode(hasVpnInterface = true, rootMode = false))
        assertEquals("root", SshStartReport.runMode(hasVpnInterface = false, rootMode = true))
        assertEquals("proxy-only", SshStartReport.runMode(hasVpnInterface = false, rootMode = false))
    }
}
