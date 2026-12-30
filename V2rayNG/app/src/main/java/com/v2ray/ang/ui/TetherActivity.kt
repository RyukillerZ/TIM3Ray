package com.v2ray.ang.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.hotspot.PAIRING_CODE_LENGTH
import com.v2ray.ang.hotspot.PairingState
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherText
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppDivider
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.CollapsiblePreferenceGroupHeader
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.ui.compose.SettingsSwitchItem
import com.v2ray.ang.ui.compose.colorFabActive
import com.v2ray.ang.ui.compose.colorFabInactiveDark
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * TIM3Ray "Hotspot without setup": devices only join the phone's hotspot. Full VPN carries them
 * through the VPN, Direct straight over the phone's own data. Works by itself, or through Shizuku.
 */
class TetherActivity : BaseComponentActivity() {

    private val viewModel: TetherViewModel by viewModels()

    /** Whatever the answer: without notifications the code is typed on this screen instead. */
    private val setupPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { beginSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.onReturned()
                viewModel.followTraffic()
            }
        }
    }

    private fun setUp() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            // The search for Android's pairing dialog
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) beginSetup() else setupPermissions.launch(wanted.toTypedArray())
    }

    private fun beginSetup() = when (viewModel.startSetup()) {
        TetherViewModel.SetupStep.WIRELESS_DEBUGGING -> openDeveloperOptions(WIRELESS_DEBUGGING)
        TetherViewModel.SetupStep.DEVELOPER_OPTIONS -> openAboutPhone()
        TetherViewModel.SetupStep.PERMISSION ->
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun openAboutPhone() = open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

    /** What the hotspot waits for; it starts when the user comes back. */
    private fun openDebugging() {
        viewModel.onSettingsOpened()
        openDeveloperOptions(if (viewModel.state.value.needsDebugging) USB_DEBUGGING else WIRELESS_DEBUGGING)
    }

    /** Developer options, at one of its switches. */
    private fun openDeveloperOptions(at: String) = open(
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(":settings:fragment_args_key", at)
    )

    private fun open(settings: Intent) {
        for (next in listOf(settings, Intent(Settings.ACTION_SETTINGS))) {
            try {
                return startActivity(next)
            } catch (e: ActivityNotFoundException) {
                LogUtil.w(AppConfig.TAG, "Hotspot: no such settings screen (component=tim3-embedded)", e)
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        val state by viewModel.state.collectAsStateWithLifecycle()
        TetherScreen(
            state = state,
            onBackClick = { finish() },
            onChooseMode = viewModel::chooseMode,
            onChooseTransport = viewModel::chooseTransport,
            onSetUp = ::setUp,
            onEnterCode = viewModel::enterCode,
            onStart = viewModel::start,
            onStop = viewModel::stop,
            onResolveShizuku = viewModel::resolveShizuku,
            onOpenDebugging = ::openDebugging,
            onOpenAboutPhone = ::openAboutPhone,
            onKeepDebugging = viewModel::keepDebugging,
        )
    }

    private companion object {
        /** Android's own names for the switches in its Developer options. */
        const val WIRELESS_DEBUGGING = "toggle_adb_wireless"
        const val USB_DEBUGGING = "enable_adb"
    }
}

@Composable
fun TetherScreen(
    state: TetherViewModel.UiState,
    onBackClick: () -> Unit,
    onChooseMode: (TetherMode) -> Unit,
    onChooseTransport: (Boolean) -> Unit,
    onSetUp: () -> Unit,
    onEnterCode: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onResolveShizuku: () -> Unit,
    onOpenDebugging: () -> Unit,
    onOpenAboutPhone: () -> Unit,
    onKeepDebugging: (Boolean) -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = { AppTopBar(title = stringResource(R.string.tim3_tether_title), onBackClick = onBackClick) }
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
                TetherNote(stringResource(R.string.tim3_tether_unsupported))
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

            Column(Modifier.selectableGroup()) {
                TetherModeRow(
                    title = stringResource(R.string.tim3_tether_mode_vpn),
                    summary = stringResource(R.string.tim3_tether_mode_vpn_summary),
                    isSelected = state.mode == TetherMode.VPN,
                    isEnabled = state.canChooseMode,
                    onSelect = { onChooseMode(TetherMode.VPN) },
                )
                TetherModeRow(
                    title = stringResource(R.string.tim3_tether_mode_direct),
                    summary = stringResource(R.string.tim3_tether_mode_direct_summary),
                    isSelected = state.mode == TetherMode.DIRECT,
                    isEnabled = state.canChooseMode,
                    onSelect = { onChooseMode(TetherMode.DIRECT) },
                )
            }
            AppDivider()
            TetherNote(stringResource(R.string.tim3_tether_notes))
            if (state.isEmbedded) TetherGuide(state.isDebuggingRefused)
            TransportChooser(state, onChooseTransport)
            NavigationBarsSpacer()
        }
    }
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
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Same colours as the connect button: teal while it works, grey while it does not.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .background(if (isOn) colorFabActive else colorFabInactiveDark, CircleShape),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tim3_hotspot_24dp),
                        contentDescription = null,
                        tint = Color.White,
                    )
                }
                Spacer(Modifier.width(16.dp))
                Column(
                    Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Text(
                        text = TetherText.line(context, state.runningMode, state.status),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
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
                    colors = ButtonDefaults.buttonColors(containerColor = colorFabActive, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(if (state.needsSetup) R.string.tim3_tether_set_up else R.string.tim3_tether_start))
                }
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
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .alpha(if (isEnabled || isSelected) 1f else 0.38f)
            .padding(16.dp),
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
