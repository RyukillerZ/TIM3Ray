package com.v2ray.ang.hotspot

import com.v2ray.ang.hotspot.PerAppVpnRules.HELPER_PACKAGE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PerAppVpnRulesTest {

    private val apps = setOf("com.whatsapp", "com.shopee.my")

    @Test
    fun listsAreUntouched_untilFullVpnHotspotIsUsed() {
        for (isBypass in listOf(true, false)) {
            assertEquals(apps, PerAppVpnRules.appsForVpn(apps, isBypass, usesFullVpnHotspot = false))
        }
    }

    @Test
    fun chosenAppsOnly_takesTheHelperIn() {
        assertEquals(apps + HELPER_PACKAGE, PerAppVpnRules.appsForVpn(apps, isBypassList = false, usesFullVpnHotspot = true))
    }

    @Test
    fun bypassList_staysAsTheUserMadeIt() {
        assertEquals(apps, PerAppVpnRules.appsForVpn(apps, isBypassList = true, usesFullVpnHotspot = true))
    }

    @Test
    fun runningVpnRestarts_onlyWhenItsListLeavesTheHelperOut() {
        fun needs(isOn: Boolean = true, list: Set<String> = apps, isBypass: Boolean = false, isUsed: Boolean = false) =
            PerAppVpnRules.needsRestart(isOn, list, isBypass, isUsed)
        assertTrue(needs())
        assertFalse(needs(isOn = false))
        assertFalse(needs(list = emptySet()))
        assertFalse(needs(isBypass = true))
        assertFalse(needs(isUsed = true))
        assertFalse(needs(list = apps + HELPER_PACKAGE))
    }
}
