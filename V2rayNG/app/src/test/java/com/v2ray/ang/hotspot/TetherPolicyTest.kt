package com.v2ray.ang.hotspot

import com.v2ray.ang.hotspot.TetherPolicy.Observation
import com.v2ray.ang.hotspot.TetherPolicy.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress

class TetherPolicyTest {

    private val own = 100L
    private val phoneData = 200L
    private fun ip(text: String) = InetAddress.getByName(text)
    private fun dns(vararg servers: String) =
        TetherPolicy.dnsServers(servers.map(::ip)).map { it.hostAddress }

    @Test
    fun hotspotRoutedToUs_isKept() {
        assertEquals(Verdict.Keep(TetherPhase.ON), TetherPolicy.judge(Observation(true, own, own, true)))
    }

    @Test
    fun withoutVpn_theHotspotStaysButWaits() {
        assertEquals(Verdict.Keep(TetherPhase.WAITING), TetherPolicy.judge(Observation(true, own, own, false)))
    }

    @Test
    fun hotspotRoutedPastUs_isTurnedOff_whateverTheVpnDoes() {
        for (hasOutgoing in listOf(true, false)) {
            assertEquals(
                Verdict.End(TetherEnd.BYPASSED),
                TetherPolicy.judge(Observation(true, own, phoneData, hasOutgoing))
            )
        }
    }

    @Test
    fun missingRoute_isGivenTime() {
        assertEquals(Verdict.UpstreamMissing, TetherPolicy.judge(Observation(true, own, null, true)))
    }

    @Test
    fun hotspotTurnedOffInAndroid_endsQuietly_evenWithAnotherRoute() {
        assertEquals(Verdict.End(TetherEnd.HOTSPOT_OFF), TetherPolicy.judge(Observation(false, own, null, true)))
        assertEquals(Verdict.End(TetherEnd.HOTSPOT_OFF), TetherPolicy.judge(Observation(false, own, phoneData, true)))
    }

    @Test
    fun idle_needsNoDeviceAndNoTraffic() {
        assertTrue(TetherPolicy.isIdle(clients = 0, carriedBefore = 500, carriedNow = 500))
        assertFalse(TetherPolicy.isIdle(clients = 1, carriedBefore = 500, carriedNow = 500))
        // a phone that does not report its hotspot devices
        assertFalse(TetherPolicy.isIdle(clients = 0, carriedBefore = 500, carriedNow = 501))
    }

    @Test
    fun ourNetworkMustBeReportedBeforeThePhonesOwn() {
        fun inTime(vararg order: String, own: String? = "ours", rivals: Set<String> = setOf("wifi")) =
            TetherPolicy.isSeenInTime(order.toList(), own, rivals)
        assertTrue(inTime("ours", "wifi"))
        assertTrue(inTime("data", "vpn", "ours", "wifi"))
        assertTrue(inTime("vpn", "ours"))
        assertFalse(inTime("wifi", "ours"))
        assertFalse(inTime("vpn", "wifi", "data", "ours"))
        assertFalse(inTime("wifi"))
        assertFalse(inTime())
        assertFalse(inTime("wifi", own = null))
        // with mobile data connected as well, tethering may take that one
        assertFalse(inTime("data", "vpn", "ours", "wifi", rivals = setOf("wifi", "data")))
        assertTrue(inTime("vpn", "ours", "data", "wifi", rivals = setOf("wifi", "data")))
        assertTrue(inTime("data", "ours", rivals = emptySet()))
    }

    @Test
    fun dns_usesTheNetworksOwn_thenOnePublic() {
        assertEquals(listOf("10.0.0.1", "1.1.1.1"), dns("10.0.0.1"))
        assertEquals(listOf("10.0.0.1", "10.0.0.2", "1.1.1.1"), dns("10.0.0.1", "10.0.0.2", "10.0.0.3"))
        assertEquals(listOf("1.1.1.1"), dns("1.1.1.1"))
    }

    @Test
    fun dns_leavesOutWhatTheHotspotCannotReach() {
        assertEquals(TetherPolicy.FALLBACK_DNS, dns())
        assertEquals(TetherPolicy.FALLBACK_DNS, dns("2001:4860:4860::8888", "127.0.0.1", "0.0.0.0"))
        assertEquals(listOf("9.9.9.9", "1.1.1.1"), dns("2001:4860:4860::8888", "9.9.9.9"))
    }

    @Test
    fun codesCrossToAnotherProcess_soTheyNeverChange() {
        assertEquals(mapOf("VPN" to 1, "DIRECT" to 2), TetherMode.entries.associate { it.name to it.code })
        assertEquals(listOf(0, 1, 2, 3, 4), TetherPhase.entries.map { it.code })
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), TetherEnd.entries.map { it.code })
        assertNull(TetherMode.of(0))
        assertEquals(TetherPhase.OFF, TetherPhase.of(99))
        assertEquals(TetherEnd.FAILED, TetherEnd.of(99))
    }

    @Test
    fun onlyEndingsNobodySeesLeaveANotification() {
        val noticed = TetherEnd.entries.filter { TetherText.endNotice(it) != null }
        assertEquals(listOf(TetherEnd.BYPASSED, TetherEnd.HELPER_LOST, TetherEnd.LEFT_ON, TetherEnd.PHONE_TIMER), noticed)
        assertEquals(listOf(TetherEnd.NONE, TetherEnd.USER), TetherEnd.entries.filter { TetherText.endText(it) == null })
    }

    @Test
    fun hotspotOffWithoutDevices_forAsLongAsTheTimer_isTheTimer() {
        val limit = TetherPolicy.IDLE_LIMIT_MS
        assertEquals(TetherEnd.IDLE, TetherPolicy.whyHotspotOff(limit, isKeptOn = false))
        assertEquals(TetherEnd.IDLE, TetherPolicy.whyHotspotOff(limit - 5_000, isKeptOn = false))
        assertEquals(TetherEnd.HOTSPOT_OFF, TetherPolicy.whyHotspotOff(limit / 2, isKeptOn = false))
        assertEquals(TetherEnd.HOTSPOT_OFF, TetherPolicy.whyHotspotOff(null, isKeptOn = false))
    }

    @Test
    fun keptOn_butOffAnyway_pointsToThePhone_onlyWithoutDevices() {
        assertEquals(TetherEnd.PHONE_TIMER, TetherPolicy.whyHotspotOff(5 * 60_000L, isKeptOn = true))
        assertEquals(TetherEnd.HOTSPOT_OFF, TetherPolicy.whyHotspotOff(20_000L, isKeptOn = true))
        assertEquals(TetherEnd.HOTSPOT_OFF, TetherPolicy.whyHotspotOff(null, isKeptOn = true))
    }
}
