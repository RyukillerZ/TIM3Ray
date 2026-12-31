package com.v2ray.ang.hotspot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DebugSwitchTest {

    @Test
    fun restartWhileSharing_leavesDebuggingToTurnOff() {
        assertTrue(DebugSwitch.isLeftover(since = 7, boot = 8, isUpdate = false))
    }

    @Test
    fun hotspotOnInThisBoot_isNoLeftover() {
        assertFalse(DebugSwitch.isLeftover(since = 8, boot = 8, isUpdate = false))
    }

    @Test
    fun appUpdateWhileSharing_isALeftover() {
        assertTrue(DebugSwitch.isLeftover(since = 8, boot = 8, isUpdate = true))
    }

    @Test
    fun usbDebuggingGoesOffAfterDeveloperOptions_becauseItEndsTheCommand() {
        assertEquals(listOf("development_settings_enabled", "adb_enabled", "adb_wifi_enabled"), DebugSwitch.settingsToTurnOff(true))
        assertEquals(listOf("adb_enabled", "adb_wifi_enabled"), DebugSwitch.settingsToTurnOff(false))
    }

    @Test
    fun debuggingTheUserTurnedOn_isLeftAlone() {
        assertFalse(DebugSwitch.isLeftover(since = 0, boot = 8, isUpdate = false))
        assertFalse(DebugSwitch.isLeftover(since = 0, boot = 8, isUpdate = true))
    }
}
