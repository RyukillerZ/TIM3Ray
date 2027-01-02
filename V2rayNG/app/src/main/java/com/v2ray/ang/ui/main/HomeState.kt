package com.v2ray.ang.ui.main

import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.ui.TetherViewModel

/** TIM3Ray: the config in use, as the Home screen names it. */
data class SelectedConfig(val guid: String, val name: String, val description: String)

/** TIM3Ray: the functions with a tile on the Home screen, as they are saved. */
data class HomeFunctions(
    val hasConfigs: Boolean = false,
    val isBlockingAds: Boolean = false,
    val isAutoSwitchOn: Boolean = false,
    /** Auto-switch has at least one backup to switch to. */
    val isAutoSwitchReady: Boolean = false,
    /** The older hotspot sharing, over a proxy, is switched on. */
    val isProxySharing: Boolean = false,
    val isBatterySaverOn: Boolean = false,
    /** The chosen config is of a kind that Battery saver does something for. */
    val isBatterySaverUsable: Boolean = false,
    /** The notification shows the speed, which Battery saver stops. */
    val isShowingSpeed: Boolean = false,
)

/** What the ping button on the Home screen says. */
internal sealed interface PingState {
    /** Not connected: there is nothing to test. */
    data object None : PingState
    data object Ready : PingState
    data object Testing : PingState

    /** The test of a whole list; [left] is its "3 / 20". */
    data class Progress(val left: String) : PingState

    /** [place] is the country and address the test reached, or null. */
    data class Delay(val millis: Long, val place: String?) : PingState

    /** Nothing came back. The core's own words for it ("EOF") are in the log, not on this screen. */
    data object Failed : PingState
}

internal fun pingState(phase: ConnectPhase, status: MainStatus): PingState = when {
    status is MainStatus.TestProgress -> PingState.Progress(status.progress)
    status is MainStatus.Testing -> PingState.Testing
    phase == ConnectPhase.CHECKING -> PingState.Testing
    !phase.isRunning -> PingState.None
    status is MainStatus.ConnectionTest -> with(status.result) {
        if (delayMillis < 0) PingState.Failed
        else PingState.Delay(delayMillis, listOfNotNull(country, ipAddress).joinToString(" · ").ifEmpty { null })
    }

    phase == ConnectPhase.NO_INTERNET -> PingState.Failed
    else -> PingState.Ready
}

/** The colour a delay is shown in. */
internal enum class PingQuality { GOOD, FAIR, SLOW }

internal fun pingQuality(millis: Long): PingQuality = when {
    millis <= 300 -> PingQuality.GOOD
    millis <= 800 -> PingQuality.FAIR
    else -> PingQuality.SLOW
}

/** How a tile looks: only [IN_USE] glows. */
internal enum class TileState { OFF, ON, IN_USE }

/** A function of the VPN is in use only while the VPN is. */
internal fun vpnTileState(isOn: Boolean, phase: ConnectPhase): TileState = when {
    !isOn -> TileState.OFF
    phase == ConnectPhase.CONNECTED -> TileState.IN_USE
    else -> TileState.ON
}

/** On, but without a glow, with a config it changes nothing for. */
internal fun batterySaverTileState(functions: HomeFunctions, phase: ConnectPhase): TileState = when {
    functions.isBatterySaverOn && !functions.isBatterySaverUsable -> TileState.ON
    else -> vpnTileState(functions.isBatterySaverOn, phase)
}

internal fun hotspotTileState(phase: TetherPhase, isProxySharing: Boolean, connect: ConnectPhase): TileState = when {
    phase == TetherPhase.ON -> TileState.IN_USE
    phase.isRunning -> TileState.ON
    else -> vpnTileState(isProxySharing, connect)
}

/** What a tap on the hotspot tile does. */
internal enum class HotspotTap { START, STOP, OPEN }

/** One tap where one tap is enough; otherwise the Hotspot screen, which says what is missing. */
internal fun hotspotTap(tether: TetherViewModel.UiState, isProxySharing: Boolean): HotspotTap = when {
    tether.canStop -> HotspotTap.STOP
    tether.status.phase.isRunning || isProxySharing -> HotspotTap.OPEN
    tether.canStart && !tether.needsWireless && !tether.needsDebugging -> HotspotTap.START
    else -> HotspotTap.OPEN
}

/** A hotspot started from the tile ended in a way the user has to read about. */
internal fun needsHotspotScreen(end: TetherEnd): Boolean = when (end) {
    TetherEnd.NONE, TetherEnd.USER, TetherEnd.IDLE, TetherEnd.HOTSPOT_OFF, TetherEnd.PHONE_TIMER -> false
    else -> true
}
