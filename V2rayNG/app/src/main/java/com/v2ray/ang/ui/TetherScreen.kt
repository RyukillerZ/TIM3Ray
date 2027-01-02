package com.v2ray.ang.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.hotspot.HotspotSupport
import com.v2ray.ang.hotspot.PAIRING_CODE_LENGTH
import com.v2ray.ang.hotspot.PairingState
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherText
import com.v2ray.ang.ui.compose.AppDivider
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.CollapsiblePreferenceGroupHeader
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.ui.compose.GlowFrom
import com.v2ray.ang.ui.compose.SettingsSwitchItem
import com.v2ray.ang.ui.compose.glowCard
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.launch
import java.util.Locale

/** Android's own names for the switches in its Developer options. */
private const val WIRELESS_DEBUGGING = "toggle_adb_wireless"
private const val USB_DEBUGGING = "enable_adb"

/** The phone's own hotspot settings. Not in the SDK; where it is missing, the settings open at the top. */
private const val ACTION_HOTSPOT_SETTINGS = "android.settings.TETHER_SETTINGS"

/** "Google Play system update". Google Play answers it; not in the SDK. */
private const val ACTION_MODULE_UPDATE = "android.settings.MODULE_UPDATE_SETTINGS"

/**
 * TIM3Ray "Hotspot without setup": devices only join the phone's hotspot. Full VPN carries them
 * through the VPN, Direct straight over the phone's own data. Works by itself, or through Shizuku.
 *
 * [onBackClick] is null in the main screen's tab, [onOpenProxyHotspot] is null where that is one step back.
 */
@Composable
fun TetherRoute(
    viewModel: TetherViewModel,
    title: String,
    onBackClick: (() -> Unit)?,
    onOpenProxyHotspot: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.onReturned()
            viewModel.followTraffic()
        }
    }
    val beginSetup = {
        when (viewModel.startSetup()) {
            TetherViewModel.SetupStep.WIRELESS_DEBUGGING -> context.openDeveloperOptions(WIRELESS_DEBUGGING)
            TetherViewModel.SetupStep.DEVELOPER_OPTIONS -> context.openAboutPhone()
            TetherViewModel.SetupStep.PERMISSION -> context.openSettings(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            )
        }
    }
    // Whatever the answer: without notifications the code is typed on this screen instead.
    val setupPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { beginSetup() }

    TetherScreen(
        state = state,
        title = title,
        onBackClick = onBackClick,
        onOpenProxyHotspot = onOpenProxyHotspot,
        onChooseMode = viewModel::chooseMode,
        onChooseTransport = viewModel::chooseTransport,
        onSetUp = {
            val missing = context.missingSetupPermissions()
            if (missing.isEmpty()) beginSetup() else setupPermissions.launch(missing.toTypedArray())
        },
        onEnterCode = viewModel::enterCode,
        onStart = viewModel::start,
        onStop = viewModel::stop,
        onResolveShizuku = viewModel::resolveShizuku,
        onOpenDebugging = {
            // What the hotspot waits for; it starts when the user comes back.
            viewModel.onSettingsOpened()
            context.openDeveloperOptions(if (state.needsDebugging) USB_DEBUGGING else WIRELESS_DEBUGGING)
        },
        onOpenAboutPhone = { context.openAboutPhone() },
        onOpenSystemUpdate = { context.openSettings(Intent(ACTION_MODULE_UPDATE)) },
        onKeepDebugging = viewModel::keepDebugging,
        onTurnDeveloperOff = viewModel::turnDeveloperOff,
        onKeepOn = viewModel::keepOn,
        onOpenHotspotSettings = { context.openSettings(Intent(ACTION_HOTSPOT_SETTINGS)) },
    )
}

private fun Context.missingSetupPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    // The search for Android's pairing dialog
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
}.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }

private fun Context.openAboutPhone() = openSettings(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

/** Developer options, at one of its switches. */
private fun Context.openDeveloperOptions(at: String) = openSettings(
    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", at)
)

private fun Context.openSettings(settings: Intent) {
    for (next in listOf(settings, Intent(Settings.ACTION_SETTINGS))) {
        try {
            return startActivity(next)
        } catch (e: ActivityNotFoundException) {
            LogUtil.w(AppConfig.TAG, "Hotspot: no such settings screen (component=tim3-embedded)", e)
        }
    }
}

@Composable
fun TetherScreen(
    state: TetherViewModel.UiState,
    title: String,
    onBackClick: (() -> Unit)?,
    onOpenProxyHotspot: (() -> Unit)?,
    onChooseMode: (TetherMode) -> Unit,
    onChooseTransport: (Boolean) -> Unit,
    onSetUp: () -> Unit,
    onEnterCode: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onResolveShizuku: () -> Unit,
    onOpenDebugging: () -> Unit,
    onOpenAboutPhone: () -> Unit,
    onOpenSystemUpdate: () -> Unit,
    onKeepDebugging: (Boolean) -> Unit,
    onTurnDeveloperOff: (Boolean) -> Unit,
    onKeepOn: (Boolean) -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(title = title, onBackClick = onBackClick ?: {}, navigationIcon = if (onBackClick == null) ({}) else null)
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
        ) {
            if (!state.isSupported) {
                when (state.support) {
                    HotspotSupport.NEEDS_SYSTEM_UPDATE -> SystemUpdateEntry(onOpenSystemUpdate)
                    HotspotSupport.TOO_OLD -> TetherNote(stringResource(R.string.tim3_tether_unsupported))
                    else -> Unit
                }
                onOpenProxyHotspot?.let { ProxyHotspotEntry(it) }
                return@Column
            }
            TetherStatusCard(state, onSetUp, onStart, onStop)
            if (state.needsSetup) SetupSteps(state, onEnterCode, onOpenAboutPhone)
            if (state.needsWireless || state.needsDebugging) {
                SettingsMenuItem(
                    icon = painterResource(R.drawable.ic_settings_24dp),
                    title = stringResource(
                        if (state.needsDebugging) R.string.tim3_tether_open_usb else R.string.tim3_tether_open_wireless
                    ),
                    subtitle = stringResource(
                        if (state.needsDebugging) R.string.tim3_tether_open_usb_summary
                        else R.string.tim3_tether_open_wireless_summary
                    ),
                    onClick = onOpenDebugging,
                )
            }
            if (state.isPhoneTimerInTheWay) {
                SettingsMenuItem(
                    icon = painterResource(R.drawable.ic_settings_24dp),
                    title = stringResource(R.string.tim3_hotspot_open_settings),
                    subtitle = stringResource(R.string.tim3_tether_phone_timer_summary),
                    onClick = onOpenHotspotSettings,
                )
            }
            if (state.canKeepDebugging) {
                SettingsSwitchItem(
                    title = stringResource(R.string.tim3_tether_keep_debugging),
                    summary = stringResource(R.string.tim3_tether_keep_debugging_summary),
                    checked = state.isDebuggingKept,
                    onCheckedChange = onKeepDebugging,
                    enabled = !state.status.phase.isRunning,
                )
            }
            if (!state.isEmbedded) {
                shizukuHint(state)?.let { (title, summary) ->
                    SettingsMenuItem(
                        icon = painterResource(R.drawable.ic_lock_24dp),
                        title = stringResource(title),
                        subtitle = stringResource(summary),
                        onClick = onResolveShizuku,
                    )
                }
            }

            Text(
                text = stringResource(R.string.tim3_tether_mode_title),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            )
            Column(Modifier.selectableGroup()) {
                TetherModeRow(
                    title = stringResource(R.string.tim3_tether_mode_vpn),
                    summary = stringResource(R.string.tim3_tether_mode_vpn_summary),
                    isSelected = state.mode == TetherMode.VPN,
                    isEnabled = state.canChooseMode,
                    onSelect = { onChooseMode(TetherMode.VPN) },
                    isInUse = state.status.phase == TetherPhase.ON,
                )
                TetherModeRow(
                    title = stringResource(R.string.tim3_tether_mode_direct),
                    summary = stringResource(R.string.tim3_tether_mode_direct_summary),
                    isSelected = state.mode == TetherMode.DIRECT,
                    isEnabled = state.canChooseMode,
                    onSelect = { onChooseMode(TetherMode.DIRECT) },
                    isInUse = state.status.phase == TetherPhase.ON,
                )
            }
            // After the setup, which has enough to read already
            if (state.transportReady || state.status.phase.isRunning) NoDeviceChooser(state.isKeptOn, onKeepOn)
            onOpenProxyHotspot?.let { ProxyHotspotEntry(it) }
            if (state.canTurnDeveloperOff) OffChooser(state.isDeveloperOffWanted == true, onTurnDeveloperOff)
            TetherNote(stringResource(R.string.tim3_tether_notes))
            if (state.isEmbedded) TetherGuide(state.isDebuggingRefused)
            TransportChooser(state, onChooseTransport)
            // In the tab, the tab bar has taken care of it.
            if (onBackClick != null) NavigationBarsSpacer()
        }
    }
}

/** What becomes of a hotspot nobody uses. A change takes effect at once. */
@Composable
private fun NoDeviceChooser(isKeptOn: Boolean, onKeepOn: (Boolean) -> Unit) {
    Text(
        text = stringResource(R.string.tim3_tether_empty_title),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
    Column(Modifier.selectableGroup()) {
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_empty_off),
            summary = stringResource(R.string.tim3_tether_empty_off_summary),
            isSelected = !isKeptOn,
            isEnabled = true,
            onSelect = { onKeepOn(false) },
        )
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_empty_keep),
            summary = stringResource(R.string.tim3_tether_empty_keep_summary),
            isSelected = isKeptOn,
            isEnabled = true,
            onSelect = { onKeepOn(true) },
        )
    }
}

/** What goes off with the hotspot. A change takes effect at once. */
@Composable
private fun OffChooser(isDeveloperToo: Boolean, onChoose: (Boolean) -> Unit) {
    Text(
        text = stringResource(R.string.tim3_tether_off_title),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
    )
    Column(Modifier.selectableGroup()) {
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_off_usb),
            summary = stringResource(R.string.tim3_tether_off_usb_summary),
            isSelected = !isDeveloperToo,
            isEnabled = true,
            onSelect = { onChoose(false) },
        )
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_off_both),
            summary = stringResource(R.string.tim3_tether_off_both_summary),
            isSelected = isDeveloperToo,
            isEnabled = true,
            onSelect = { onChoose(true) },
        )
    }
}

/** Android 11 and 12: Google Play brings a newer hotspot module, without a new Android. */
@Composable
private fun SystemUpdateEntry(onOpen: () -> Unit) {
    TetherNote(stringResource(R.string.tim3_tether_needs_update))
    SettingsMenuItem(
        icon = painterResource(R.drawable.ic_settings_24dp),
        title = stringResource(R.string.tim3_tether_open_update),
        subtitle = stringResource(R.string.tim3_tether_open_update_summary),
        onClick = onOpen,
    )
}

/** The older way, over a proxy: also for phones and devices the hotspot above does not suit. */
@Composable
private fun ProxyHotspotEntry(onOpen: () -> Unit) {
    SettingsMenuItem(
        icon = painterResource(R.drawable.ic_scan_24dp),
        title = stringResource(R.string.tim3_tether_proxy_entry),
        subtitle = stringResource(R.string.tim3_tether_proxy_entry_summary),
        onClick = onOpen,
    )
}

/** The one-time setup of the built-in starter, and how far it is. */
@Composable
private fun SetupSteps(state: TetherViewModel.UiState, onEnterCode: (String) -> Unit, onOpenAboutPhone: () -> Unit) {
    TetherNote(
        stringResource(
            when {
                state.isSearchBlocked -> R.string.tim3_tether_search_blocked
                state.isDeveloperOff && !state.isPairing -> R.string.tim3_tether_developer_first
                else -> R.string.tim3_tether_setup_steps
            }
        )
    )
    if (state.isDeveloperOff) {
        SettingsMenuItem(
            icon = painterResource(R.drawable.ic_settings_24dp),
            title = stringResource(R.string.tim3_tether_open_about),
            subtitle = stringResource(R.string.tim3_tether_open_about_summary),
            onClick = onOpenAboutPhone,
        )
    }
    if (state.pairing != PairingState.OFF) {
        Text(
            text = stringResource(state.pairing.text),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (state.isPairing && !state.canNotify) CodeField(state.pairing != PairingState.WORKING, onEnterCode)
    AppDivider()
}

/** Only usable in split screen: Android's dialog closes when its app is left. */
@Composable
private fun CodeField(isEnabled: Boolean, onEnterCode: (String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    TetherNote(stringResource(R.string.tim3_tether_split_screen))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = code,
            onValueChange = { entered -> code = entered.filter { it.isDigit() }.take(PAIRING_CODE_LENGTH) },
            label = { Text(stringResource(R.string.tim3_tether_pair_code)) },
            singleLine = true,
            enabled = isEnabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f),
        )
        Button(onClick = { onEnterCode(code) }, enabled = isEnabled && code.length == PAIRING_CODE_LENGTH) {
            Text(stringResource(R.string.tim3_tether_pair))
        }
    }
}

/** What to know about USB debugging and restarts, for this phone. */
@Composable
private fun TetherGuide(isDebuggingRefused: Boolean) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    CollapsiblePreferenceGroupHeader(stringResource(R.string.tim3_tether_guide), isOpen, { isOpen = it })
    if (!isOpen) return
    TetherNote(
        stringResource(
            if (isDebuggingRefused) R.string.tim3_tether_guide_bank_by_hand else R.string.tim3_tether_guide_bank
        )
    )
    TetherNote(
        stringResource(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) R.string.tim3_tether_guide_restart_17
            else R.string.tim3_tether_guide_restart
        )
    )
    makerGuide(Build.MANUFACTURER)?.let { TetherNote(stringResource(it)) }
}

/** Phones whose settings differ from plain Android's. */
@StringRes
private fun makerGuide(maker: String): Int? = when (maker.lowercase(Locale.ROOT)) {
    "xiaomi", "redmi", "poco" -> R.string.tim3_tether_guide_xiaomi
    "samsung" -> R.string.tim3_tether_guide_samsung
    "oppo", "realme", "oneplus" -> R.string.tim3_tether_guide_oppo
    else -> null
}

/** How TIM3Ray controls the hotspot: by itself, or through the Shizuku app. */
@Composable
private fun TransportChooser(state: TetherViewModel.UiState, onChooseTransport: (Boolean) -> Unit) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    CollapsiblePreferenceGroupHeader(stringResource(R.string.tim3_tether_transport_title), isOpen, { isOpen = it })
    if (!isOpen) return
    Column(Modifier.selectableGroup()) {
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_transport_builtin),
            summary = stringResource(R.string.tim3_tether_transport_builtin_summary),
            isSelected = state.isEmbedded,
            isEnabled = state.canChooseTransport,
            onSelect = { onChooseTransport(true) },
        )
        TetherModeRow(
            title = stringResource(R.string.tim3_tether_transport_shizuku),
            summary = stringResource(R.string.tim3_tether_transport_shizuku_summary),
            isSelected = !state.isEmbedded,
            isEnabled = state.canChooseTransport,
            onSelect = { onChooseTransport(false) },
        )
    }
}

@Composable
private fun TetherStatusCard(
    state: TetherViewModel.UiState,
    onSetUp: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val phase = state.status.phase
    val isOn = phase == TetherPhase.ON
    val context = LocalContext.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .glowCard(isLit = isOn, shape = RoundedCornerShape(24.dp), from = GlowFrom.TOP)
            .padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 18.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_glow_hotspot_24dp),
            contentDescription = null,
            tint = if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = TetherText.line(context, state.runningMode, state.status),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // From the start, not only once it is on: the button below must not move under a finger.
        if (phase.isRunning) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "↓ ${state.bytesDown.toTrafficString()}   ↑ ${state.bytesUp.toTrafficString()}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // What the helper reported, small and selectable, so a user can send it on.
        val isProblem = state.status.end == TetherEnd.FAILED || state.status.end == TetherEnd.LEFT_ON
        if (phase == TetherPhase.OFF && isProblem && state.status.detail.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Text(
                    text = state.status.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        if (phase.isRunning) {
            OutlinedButton(onClick = onStop, enabled = state.canStop, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.tim3_tether_stop))
            }
        } else {
            Button(
                onClick = if (state.needsSetup) onSetUp else onStart,
                enabled = state.canStart || state.needsSetup,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (state.needsSetup) R.string.tim3_tether_set_up else R.string.tim3_tether_start))
            }
        }
    }
}

private fun shizukuHint(state: TetherViewModel.UiState): Pair<Int, Int>? = when (state.shizuku) {
    null, ShizukuState.READY -> null
    ShizukuState.NOT_INSTALLED -> R.string.tim3_tether_shizuku_get to R.string.tim3_tether_shizuku_get_summary
    ShizukuState.NOT_RUNNING -> R.string.tim3_tether_shizuku_open to R.string.tim3_tether_shizuku_open_summary
    ShizukuState.NOT_ALLOWED -> R.string.tim3_tether_shizuku_allow to R.string.tim3_tether_shizuku_allow_summary
}

@Composable
private fun TetherModeRow(
    title: String,
    summary: String,
    isSelected: Boolean,
    isEnabled: Boolean,
    onSelect: () -> Unit,
    isInUse: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 5.dp)
            .alpha(if (isEnabled || isSelected) 1f else 0.38f)
            .glowCard(isLit = isSelected && isInUse, isMarked = isSelected, shape = RoundedCornerShape(18.dp))
            .selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isSelected, onClick = null, enabled = isEnabled)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TetherNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    )
}
