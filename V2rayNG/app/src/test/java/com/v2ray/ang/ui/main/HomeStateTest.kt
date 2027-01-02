package com.v2ray.ang.ui.main

import com.v2ray.ang.R
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.hotspot.HotspotSupport
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherStatus
import com.v2ray.ang.ui.TetherViewModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HomeStateTest {

    private fun tested(delay: Long, error: String = "", country: String? = null, ip: String? = null) =
        MainStatus.ConnectionTest(ConnectionTestResult(delay, error, country, ip))

    @Test
    fun ping_isOfferedOnlyWhileConnected() {
        assertEquals(PingState.None, pingState(ConnectPhase.IDLE, MainStatus.Disconnected))
        assertEquals(PingState.None, pingState(ConnectPhase.CONNECTING, MainStatus.Connecting))
        assertEquals(PingState.None, pingState(ConnectPhase.FAILED, MainStatus.StartFailed))
        assertEquals(PingState.Ready, pingState(ConnectPhase.CONNECTED, MainStatus.Connected))
    }

    @Test
    fun ping_showsTheResult() {
        assertEquals(PingState.Testing, pingState(ConnectPhase.CONNECTED, MainStatus.Testing))
        assertEquals(PingState.Delay(42, "MY · 1.2.3.4"), pingState(ConnectPhase.CONNECTED, tested(42, country = "MY", ip = "1.2.3.4")))
        assertEquals(PingState.Delay(42, "1.2.3.4"), pingState(ConnectPhase.CONNECTED, tested(42, ip = "1.2.3.4")))
        assertEquals(PingState.Delay(0, null), pingState(ConnectPhase.CONNECTED, tested(0)))
        assertEquals(PingState.Failed, pingState(ConnectPhase.CONNECTED, tested(-1, error = "timeout")))
    }

    @Test
    fun ping_whileCheckingAndWithoutInternet() {
        assertEquals(PingState.Testing, pingState(ConnectPhase.CHECKING, MainStatus.Connecting))
        assertEquals(PingState.Failed, pingState(ConnectPhase.NO_INTERNET, MainStatus.Connected))
        assertEquals(PingState.Failed, pingState(ConnectPhase.NO_INTERNET, tested(-1, error = "timeout")))
        assertEquals(PingState.Testing, pingState(ConnectPhase.NO_INTERNET, MainStatus.Testing))
    }

    @Test
    fun ping_colourFollowsTheDelay() {
        assertEquals(PingQuality.GOOD, pingQuality(0))
        assertEquals(PingQuality.GOOD, pingQuality(300))
        assertEquals(PingQuality.FAIR, pingQuality(301))
        assertEquals(PingQuality.FAIR, pingQuality(800))
        assertEquals(PingQuality.SLOW, pingQuality(801))
    }

    @Test
    fun ping_ofAnEndedConnectionIsNotShown() {
        assertEquals(PingState.None, pingState(ConnectPhase.IDLE, tested(42)))
    }

    @Test
    fun ping_testOfTheListIsToldWithoutAConnection() {
        assertEquals(PingState.Progress("3 / 20"), pingState(ConnectPhase.IDLE, MainStatus.TestProgress("3 / 20")))
    }

    @Test
    fun vpnTile_glowsOnlyInUse() {
        assertEquals(TileState.OFF, vpnTileState(false, ConnectPhase.CONNECTED))
        assertEquals(TileState.IN_USE, vpnTileState(true, ConnectPhase.CONNECTED))
        for (phase in ConnectPhase.entries - ConnectPhase.CONNECTED) assertEquals(TileState.ON, vpnTileState(true, phase))
    }

    @Test
    fun hotspotTile_followsTheHotspot_notTheVpn() {
        assertEquals(TileState.IN_USE, hotspotTileState(TetherPhase.ON, false, ConnectPhase.IDLE))
        assertEquals(TileState.ON, hotspotTileState(TetherPhase.STARTING, false, ConnectPhase.CONNECTED))
        assertEquals(TileState.ON, hotspotTileState(TetherPhase.WAITING, false, ConnectPhase.IDLE))
        assertEquals(TileState.OFF, hotspotTileState(TetherPhase.OFF, false, ConnectPhase.CONNECTED))
    }

    @Test
    fun hotspotTile_countsProxySharing_whichNeedsTheVpn() {
        assertEquals(TileState.IN_USE, hotspotTileState(TetherPhase.OFF, true, ConnectPhase.CONNECTED))
        assertEquals(TileState.ON, hotspotTileState(TetherPhase.OFF, true, ConnectPhase.IDLE))
    }

    private val ready = TetherViewModel.UiState(isPaired = true)
    private fun ended(end: TetherEnd) = ready.copy(status = TetherStatus(TetherPhase.OFF, end))

    @Test
    fun hotspotTap_isOneTapWhereThatIsEnough() {
        assertEquals(HotspotTap.START, hotspotTap(ready, false))
        assertEquals(HotspotTap.START, hotspotTap(TetherViewModel.UiState(isEmbedded = false, shizuku = ShizukuState.READY), false))
        assertEquals(HotspotTap.STOP, hotspotTap(ready.copy(status = TetherStatus(TetherPhase.ON)), false))
        assertEquals(HotspotTap.STOP, hotspotTap(ready.copy(status = TetherStatus(TetherPhase.STARTING)), false))
        assertEquals(HotspotTap.STOP, hotspotTap(ready.copy(status = TetherStatus(TetherPhase.ON)), true))
    }

    @Test
    fun hotspotTap_opensTheScreenWhenSomethingIsMissing() {
        assertEquals(HotspotTap.OPEN, hotspotTap(TetherViewModel.UiState(isPaired = null), false))
        assertEquals(HotspotTap.OPEN, hotspotTap(TetherViewModel.UiState(isPaired = false), false))
        assertEquals(HotspotTap.OPEN, hotspotTap(ready.copy(support = HotspotSupport.TOO_OLD), false))
        assertEquals(HotspotTap.OPEN, hotspotTap(ready, true))
        assertEquals(HotspotTap.OPEN, hotspotTap(ready.copy(status = TetherStatus(TetherPhase.STOPPING)), false))
        assertEquals(HotspotTap.OPEN, hotspotTap(ended(TetherEnd.NEEDS_WIRELESS), false))
        assertEquals(HotspotTap.OPEN, hotspotTap(ended(TetherEnd.NEEDS_DEBUGGING), false))
        assertEquals(HotspotTap.START, hotspotTap(ended(TetherEnd.IDLE), false))
    }

    @Test
    fun hotspotScreen_opensForEndingsTheUserMustReadAbout() {
        val quiet = setOf(TetherEnd.NONE, TetherEnd.USER, TetherEnd.IDLE, TetherEnd.HOTSPOT_OFF, TetherEnd.PHONE_TIMER)
        for (end in TetherEnd.entries) assertEquals(end !in quiet, needsHotspotScreen(end), end.name)
    }

    @Test
    fun more_holdsEveryDestinationOnce_exceptTheOneOnTheHotspotScreen() {
        val all = moreGroups(showLogcat = true, hasPromotion = true).flatMap { it.second }
        assertEquals(all.toSet().size, all.size)
        assertEquals(MainDestination.entries.toSet() - MainDestination.Hotspot, all.toSet())
    }

    @Test
    fun more_hidesLogcatAndPromotion() {
        val groups = moreGroups(showLogcat = false, hasPromotion = false)
        val all = groups.flatMap { it.second }
        assertFalse(MainDestination.Logcat in all)
        assertFalse(MainDestination.Promotion in all)
        assertTrue(groups.none { it.second.isEmpty() })
        assertEquals(R.string.tim3_more_connection, groups.first().first)
    }

    @Test
    fun batterySaver_isOffUntilTurnedOn() {
        assertFalse(HomeFunctions().isBatterySaverOn)
        assertEquals(TileState.OFF, batterySaverTileState(HomeFunctions(isBatterySaverUsable = true), ConnectPhase.CONNECTED))
    }

    @Test
    fun batterySaver_glowsOnlyWhereItDoesSomething() {
        val on = HomeFunctions(isBatterySaverOn = true, isBatterySaverUsable = true)
        assertEquals(TileState.IN_USE, batterySaverTileState(on, ConnectPhase.CONNECTED))
        assertEquals(TileState.ON, batterySaverTileState(on, ConnectPhase.IDLE))
        assertEquals(TileState.ON, batterySaverTileState(on.copy(isBatterySaverUsable = false), ConnectPhase.CONNECTED))
    }
}
