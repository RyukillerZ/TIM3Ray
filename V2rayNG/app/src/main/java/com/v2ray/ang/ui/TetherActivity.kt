package com.v2ray.ang.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherText
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppDivider
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.PreferenceGroupHeader
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.ui.compose.colorFabActive
import com.v2ray.ang.ui.compose.colorFabInactiveDark
import kotlinx.coroutines.launch

/**
 * TIM3Ray "Hotspot without setup": devices only join the phone's hotspot. Full VPN carries them
 * through the VPN, Direct straight over the phone's own data. Works through Shizuku.
 */
class TetherActivity : BaseComponentActivity() {

    private val viewModel: TetherViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { viewModel.followTraffic() }
        }
    }

    private fun openDeveloperOptions() {
        val candidates = listOf(
            Intent("android.settings.APPLICATION_DEVELOPMENT_SETTINGS"),
            Intent(android.provider.Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            try {
                startActivity(intent); return
            } catch (_: Exception) {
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
            onPair = viewModel::pair,
            onStart = viewModel::start,
            onStop = viewModel::stop,
            onResolveShizuku = viewModel::resolveShizuku,
            onOpenDeveloperOptions = { openDeveloperOptions() },
        )
    }
}

@Composable
fun TetherScreen(
    state: TetherViewModel.UiState,
    onBackClick: () -> Unit,
    onChooseMode: (TetherMode) -> Unit,
    onChooseTransport: (Boolean) -> Unit,
    onPair: (String) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onResolveShizuku: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = { AppTopBar(title = stringResource(R.string.tim3_tether_title), onBackClick = onBackClick) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            if (!state.isSupported) {
                TetherNote(stringResource(R.string.tim3_tether_unsupported))
                return@Column
            }
            TetherStatusCard(state, onStart, onStop)

            // How TIM3Ray controls the hotspot: built-in (no Shizuku app) or the Shizuku app.
            if (state.canChooseTransport || !state.transportReady) {
                PreferenceGroupHeader(stringResource(R.string.tim3_tether_transport_title))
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
                AppDivider()
                if (state.isEmbedded) {
                    EmbeddedSetup(state, onPair, onOpenDeveloperOptions)
                } else {
                    shizukuHint(state)?.let { (title, summary) ->
                        SettingsMenuItem(
                            icon = painterResource(R.drawable.ic_lock_24dp),
                            title = stringResource(title),
                            subtitle = stringResource(summary),
                            onClick = onResolveShizuku,
                        )
                    }
                }
                AppDivider()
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
            NavigationBarsSpacer()
        }
    }
}

@Composable
private fun TetherStatusCard(state: TetherViewModel.UiState, onStart: () -> Unit, onStop: () -> Unit) {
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
                    onClick = onStart,
                    enabled = state.canStart,
                    colors = ButtonDefaults.buttonColors(containerColor = colorFabActive, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.tim3_tether_start))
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
private fun EmbeddedSetup(
    state: TetherViewModel.UiState,
    onPair: (String) -> Unit,
    onOpenDeveloperOptions: () -> Unit,
) {
    if (state.isPaired) {
        TetherNote(stringResource(R.string.tim3_tether_builtin_ready))
        TetherNote(rememberRebootGuide())
        return
    }
    TetherNote(stringResource(R.string.tim3_tether_pair_steps))
    SettingsMenuItem(
        icon = painterResource(R.drawable.ic_settings_24dp),
        title = stringResource(R.string.tim3_tether_open_developer),
        subtitle = stringResource(R.string.tim3_tether_open_developer_summary),
        onClick = onOpenDeveloperOptions,
    )
    var code by rememberSaveable { mutableStateOf("") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedTextField(
            value = code,
            onValueChange = { entered -> code = entered.filter { it.isDigit() }.take(TetherViewModel.PAIR_CODE_LENGTH) },
            label = { Text(stringResource(R.string.tim3_tether_pair_code)) },
            singleLine = true,
            enabled = !state.isPairing,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.weight(1f),
        )
        if (state.isPairing) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
        } else {
            Button(
                onClick = { onPair(code) },
                enabled = code.length == TetherViewModel.PAIR_CODE_LENGTH,
                colors = ButtonDefaults.buttonColors(containerColor = colorFabActive, contentColor = Color.White),
            ) {
                Text(stringResource(R.string.tim3_tether_pair))
            }
        }
    }
    state.pairError?.let { TetherNote(stringResource(R.string.tim3_tether_pair_failed, it)) }
    TetherNote(rememberRebootGuide())
}

/** One line of after-restart guidance, by Android version. */
@Composable
private fun rememberRebootGuide(): String = stringResource(
    when {
        android.os.Build.VERSION.SDK_INT >= 37 -> R.string.tim3_tether_reboot_a17
        else -> R.string.tim3_tether_reboot_a13
    }
)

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
