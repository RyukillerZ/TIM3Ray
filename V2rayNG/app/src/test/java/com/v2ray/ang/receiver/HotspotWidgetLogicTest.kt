package com.v2ray.ang.receiver

import com.v2ray.ang.receiver.HotspotWidgetLogic.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HotspotWidgetLogicTest {

    @Test
    fun turningOnWithVpnOffConnectsTheVpn() {
        assertEquals(HotspotWidgetLogic.Step(true, Action.START_VPN), HotspotWidgetLogic.onTap(sharing = false, vpnRunning = false))
    }

    @Test
    fun turningOnWithVpnRunningRestartsItOnTheHotspotAddress() {
        assertEquals(HotspotWidgetLogic.Step(true, Action.RESTART_VPN), HotspotWidgetLogic.onTap(sharing = false, vpnRunning = true))
    }

    @Test
    fun turningOffWithVpnRunningRestartsItOnLoopbackOnly() {
        assertEquals(HotspotWidgetLogic.Step(false, Action.RESTART_VPN), HotspotWidgetLogic.onTap(sharing = true, vpnRunning = true))
    }

    @Test
    fun turningOffWithVpnOffDoesNothingElse() {
        assertEquals(HotspotWidgetLogic.Step(false, Action.NONE), HotspotWidgetLogic.onTap(sharing = true, vpnRunning = false))
    }
}
