package com.v2ray.ang.hotspot

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeveloperOptionsTest {

    private val on = "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity"
    private val off = "com.android.settings.development.DevelopmentSettingsDisabledActivity"

    @Test
    fun android17_hidesTheSetting_soZeroMeansNothing() {
        assertFalse(DeveloperOptions.isOff(on, setting = 0, sdk = 37))
        assertFalse(DeveloperOptions.isOff(null, setting = 0, sdk = 38))
    }

    @Test
    fun theScreenAndroidOpens_tellsOnEveryVersion() {
        assertTrue(DeveloperOptions.isOff(off, setting = 0, sdk = 37))
        assertTrue(DeveloperOptions.isOff(off, setting = 1, sdk = 34))
    }

    @Test
    fun olderAndroid_isBelieved() {
        assertTrue(DeveloperOptions.isOff(on, setting = 0, sdk = 36))
        assertFalse(DeveloperOptions.isOff(on, setting = 1, sdk = 33))
    }

    @Test
    fun unknown_doesNotStandInTheWay() {
        assertFalse(DeveloperOptions.isOff(null, setting = null, sdk = 33))
    }
}
