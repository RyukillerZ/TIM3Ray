package com.v2ray.ang.ui.main

import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.ui.TetherViewModel
import com.v2ray.ang.ui.compose.GlowFrom
import com.v2ray.ang.ui.compose.glowCard
import com.v2ray.ang.ui.compose.pingGoodColor
import java.util.Date

internal val SCREEN_MAX_WIDTH = 480.dp
internal val CARD_SHAPE = RoundedCornerShape(18.dp)

/** The connect button's area: smaller on a short screen, so the tiles below stay in view. */
private val BUTTON_AREA_MAX = 288.dp
private val BUTTON_AREA_MIN = 104.dp

/** What is below the button, and room for one more row of tiles. */
private val BELOW_BUTTON = 374.dp
private val ROOM_FOR_MORE = 74.dp
private const val TILES_PER_ROW = 2

/** One function on the Home screen. A new one needs only another entry in [HomeScreen]'s list. */
private class HomeTile(
    @DrawableRes val iconRes: Int,
    val label: String,
    val state: TileState,
    val stateText: String,
    val onTap: () -> Unit,
)

/** TIM3Ray: connect, what is in use, and the functions used most. */
@Composable
internal fun HomeScreen(
    uiState: MainUiState,
    isLoading: Boolean,
    tether: TetherViewModel.UiState,
    onAction: (MainAction) -> Unit,
    onOpenAutoSwitch: () -> Unit,
    onTapHotspot: () -> Unit,
) {
    val phase = uiState.connectPhase
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        HomeTopBar(isLoading, onAction)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val buttonArea = (maxHeight - BELOW_BUTTON - ROOM_FOR_MORE).coerceIn(BUTTON_AREA_MIN, BUTTON_AREA_MAX)
            Column(
                Modifier
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .widthIn(max = SCREEN_MAX_WIDTH)
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ConnectButton(
                    phase = phase,
                    areaHeight = buttonArea,
                    onClick = { onAction(MainAction.ToggleService) },
                )
                ConnectionText(phase, uiState.connectedSince)
                Spacer(Modifier.height(12.dp))
                PingButton(pingState(phase, uiState.status), onTest = { onAction(MainAction.TestCurrentServer) })
                ConfigCard(
                    config = uiState.selectedConfig,
                    hasConfigs = uiState.functions.hasConfigs,
                    isInUse = phase == ConnectPhase.CONNECTED,
                    onOpen = { onAction(MainAction.SelectTab(MainTab.CONFIG)) },
                )
                Spacer(Modifier.height(12.dp))
                var isExplainingSaver by rememberSaveable { mutableStateOf(false) }
                Tiles(homeTiles(uiState, tether, onAction, onOpenAutoSwitch, onTapHotspot, onExplainSaver = { isExplainingSaver = true }))
                if (isExplainingSaver) {
                    BatterySaverDialog(
                        isShowingSpeed = uiState.functions.isShowingSpeed,
                        onTurnOn = {
                            isExplainingSaver = false
                            onAction(MainAction.SetBatterySaver(true))
                        },
                        onDismiss = { isExplainingSaver = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun homeTiles(
    uiState: MainUiState,
    tether: TetherViewModel.UiState,
    onAction: (MainAction) -> Unit,
    onOpenAutoSwitch: () -> Unit,
    onTapHotspot: () -> Unit,
    onExplainSaver: () -> Unit,
): List<HomeTile> {
    val functions = uiState.functions
    val isAutoSwitching = functions.isAutoSwitchOn && functions.isAutoSwitchReady
    val hotspot = tether.status.phase
    return listOf(
        HomeTile(
            iconRes = R.drawable.ic_glow_shield_24dp,
            label = stringResource(R.string.title_pref_tim3_adblock),
            state = vpnTileState(functions.isBlockingAds, uiState.connectPhase),
            stateText = onOff(functions.isBlockingAds),
            onTap = { onAction(MainAction.SetBlockAds(!functions.isBlockingAds)) },
        ),
        HomeTile(
            iconRes = R.drawable.ic_glow_switch_24dp,
            label = stringResource(R.string.tim3_tile_auto_switch),
            state = vpnTileState(isAutoSwitching, uiState.connectPhase),
            stateText = if (functions.isAutoSwitchReady) onOff(isAutoSwitching) else stringResource(R.string.tim3_tile_set_up),
            onTap = {
                if (functions.isAutoSwitchReady) onAction(MainAction.SetAutoSwitch(!isAutoSwitching)) else onOpenAutoSwitch()
            },
        ),
        HomeTile(
            iconRes = R.drawable.ic_glow_hotspot_24dp,
            label = stringResource(R.string.tim3_tab_hotspot),
            state = hotspotTileState(hotspot, functions.isProxySharing, uiState.connectPhase),
            stateText = when (hotspot) {
                TetherPhase.STARTING -> stringResource(R.string.tim3_tile_starting)
                TetherPhase.STOPPING -> stringResource(R.string.tim3_tile_stopping)
                TetherPhase.WAITING -> stringResource(R.string.tim3_tile_waiting)
                TetherPhase.ON -> onOff(true)
                TetherPhase.OFF -> onOff(functions.isProxySharing)
            },
            onTap = onTapHotspot,
        ),
        HomeTile(
            iconRes = R.drawable.ic_glow_battery_24dp,
            label = stringResource(R.string.tim3_tile_battery_saver),
            state = batterySaverTileState(functions, uiState.connectPhase),
            stateText = onOff(functions.isBatterySaverOn),
            onTap = { if (functions.isBatterySaverOn) onAction(MainAction.SetBatterySaver(false)) else onExplainSaver() },
        ),
    )
}

@Composable
private fun onOff(isOn: Boolean): String = stringResource(if (isOn) R.string.tim3_tile_on else R.string.tim3_tile_off)

@Composable
private fun HomeTopBar(isLoading: Boolean, onAction: (MainAction) -> Unit) {
    Column(Modifier.statusBarsPadding()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Wordmark()
            Spacer(Modifier.weight(1f))
            ImportMenuButton(onAction)
        }
        if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** The logo with the name written out, in the theme's colours. */
@Composable
private fun Wordmark(modifier: Modifier = Modifier) {
    val name = stringResource(R.string.app_name)
    Box(modifier.semantics(mergeDescendants = true) { contentDescription = name }) {
        Icon(painterResource(R.drawable.tim3_wordmark_ink), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        Icon(painterResource(R.drawable.tim3_wordmark_accent), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun ConnectionText(phase: ConnectPhase, connectedSince: Long?) {
    val context = LocalContext.current
    val title = stringResource(
        when (phase) {
            ConnectPhase.IDLE -> R.string.connection_not_connected
            ConnectPhase.CONNECTING, ConnectPhase.CHECKING -> R.string.tim3_connection_connecting
            ConnectPhase.CONNECTED -> R.string.tim3_home_connected
            ConnectPhase.NO_INTERNET -> R.string.tim3_home_no_internet
            ConnectPhase.FAILED -> R.string.tim3_home_failed
        }
    )
    val detail = when (phase) {
        ConnectPhase.IDLE -> stringResource(R.string.tim3_home_tap_connect)
        ConnectPhase.CONNECTING -> stringResource(R.string.tim3_home_tap_cancel)
        ConnectPhase.CHECKING -> stringResource(R.string.tim3_home_checking)
        ConnectPhase.NO_INTERNET -> stringResource(R.string.tim3_home_no_internet_hint)
        ConnectPhase.FAILED -> stringResource(R.string.tim3_home_tap_retry)
        // The time it began, not a running clock: that would draw the screen again every second.
        ConnectPhase.CONNECTED -> if (connectedSince == null) stringResource(R.string.tim3_home_tap_disconnect) else {
            val time = remember(connectedSince) { DateFormat.getTimeFormat(context).format(Date(connectedSince)) }
            stringResource(R.string.tim3_home_since, time)
        }
    }
    Column(
        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = when (phase) {
                ConnectPhase.CONNECTED -> MaterialTheme.colorScheme.primary
                ConnectPhase.FAILED, ConnectPhase.NO_INTERNET -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private const val PING_FADE_MS = 220
private const val PING_SWEEP_MS = 2_500
private const val PING_SWEEP_WAITING = 0.9f
private const val PING_DONE_MS = 260

/**
 * The last test's result; a tap tests again. Once after connecting it is tested by itself, never later.
 *
 * Battery: while testing, a light runs through once and waits; the text only fades over. Then all is still.
 */
@Composable
private fun PingButton(state: PingState, onTest: () -> Unit) {
    val isEnabled = state is PingState.Ready || state is PingState.Delay || state is PingState.Failed
    val isTesting = state is PingState.Testing
    val scheme = MaterialTheme.colorScheme
    val sweep = remember { Animatable(0f) }
    val sweepAlpha = remember { Animatable(0f) }
    LaunchedEffect(isTesting) {
        if (isTesting) {
            sweep.snapTo(0f)
            sweepAlpha.snapTo(1f)
            sweep.animateTo(PING_SWEEP_WAITING, tween(PING_SWEEP_MS, easing = LinearOutSlowInEasing))
        } else if (sweepAlpha.value > 0f) {
            sweep.animateTo(1f, tween(PING_DONE_MS))
            sweepAlpha.animateTo(0f, tween(PING_DONE_MS))
        }
    }
    val dot = when (state) {
        is PingState.Delay -> when (pingQuality(state.millis)) {
            PingQuality.GOOD -> pingGoodColor()
            PingQuality.FAIR -> scheme.primary
            PingQuality.SLOW -> scheme.error
        }

        PingState.Failed -> scheme.error
        PingState.Testing -> scheme.primary
        else -> scheme.outline
    }
    val testLabel = stringResource(R.string.connection_test_pending)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            // A result must not change the button's size.
            .widthIn(min = 136.dp)
            .clip(CircleShape)
            .clickable(enabled = isEnabled, role = Role.Button, onClickLabel = testLabel, onClick = onTest)
            .padding(vertical = 4.dp)
            .clip(CircleShape)
            .drawBehind {
                if (sweepAlpha.value > 0f) {
                    drawRect(scheme.primary, size = Size(size.width * sweep.value, size.height), alpha = 0.18f * sweepAlpha.value)
                }
            }
            .border(1.dp, scheme.outlineVariant, CircleShape)
            .padding(horizontal = 18.dp, vertical = 9.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(targetState = state to dot, animationSpec = tween(PING_FADE_MS), label = "ping") { (shown, dotColor) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Box(Modifier.size(8.dp).background(dotColor, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = pingText(shown),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (shown is PingState.None || shown is PingState.Progress) scheme.onSurfaceVariant else scheme.onSurface,
                )
            }
        }
    }
    // Always there, so that a result does not move the tiles below.
    Box(Modifier.heightIn(min = 24.dp)) {
        val detail = (state as? PingState.Delay)?.place
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun pingText(state: PingState): String = when (state) {
    PingState.None -> stringResource(R.string.tim3_home_no_ping)
    PingState.Ready -> stringResource(R.string.tim3_home_check_ping)
    PingState.Testing -> stringResource(R.string.connection_test_testing)
    is PingState.Progress -> stringResource(R.string.connection_running_task_left, state.left)
    is PingState.Delay -> stringResource(R.string.server_test_delay_value, state.millis)
    PingState.Failed -> stringResource(R.string.tim3_home_check_again)
}

@Composable
private fun ConfigCard(config: SelectedConfig?, hasConfigs: Boolean, isInUse: Boolean, onOpen: () -> Unit) {
    val changeLabel = stringResource(R.string.tim3_acc_change_config)
    Row(
        Modifier
            .fillMaxWidth()
            .glowCard(isLit = isInUse && config != null, shape = CARD_SHAPE)
            .clickable(role = Role.Button, onClickLabel = changeLabel, onClick = onOpen)
            .heightIn(min = 72.dp)
            .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = config?.name?.ifBlank { config.description } ?: stringResource(if (hasConfigs) R.string.tim3_home_none_chosen else R.string.tim3_home_no_config),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = config?.description ?: stringResource(if (hasConfigs) R.string.tim3_home_none_chosen_hint else R.string.tim3_home_no_config_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(painterResource(R.drawable.ic_glow_chevron_24dp), contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

/** Rows of two; an incomplete row keeps its tiles at the same width. */
@Composable
private fun Tiles(tiles: List<HomeTile>, gap: Dp = 10.dp) {
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        tiles.chunked(TILES_PER_ROW).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                row.forEach { tile -> Tile(tile, Modifier.weight(1f).fillMaxHeight()) }
                repeat(TILES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Tile(tile: HomeTile, modifier: Modifier) {
    val isOn = tile.state != TileState.OFF
    val accent: Color = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier
            .glowCard(isLit = tile.state == TileState.IN_USE, shape = CARD_SHAPE, from = GlowFrom.BOTTOM)
            .clickable(role = Role.Switch, onClick = tile.onTap)
            .semantics(mergeDescendants = true) {
                toggleableState = ToggleableState(isOn)
                stateDescription = tile.stateText
            }
            .heightIn(min = 64.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(tile.iconRes), contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(tile.label, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(tile.stateText, style = MaterialTheme.typography.bodySmall, color = accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
