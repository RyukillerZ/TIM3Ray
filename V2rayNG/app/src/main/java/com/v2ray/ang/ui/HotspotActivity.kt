package com.v2ray.ang.ui

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.provider.Settings
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.handler.HotspotNameResponder
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppDivider
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.ui.compose.SettingsSwitchItem
import kotlinx.coroutines.launch

/**
 * TIM3Ray Hotspot mode: share the VPN with devices on the phone's hotspot through the local proxy.
 * Android does not send hotspot traffic through a VPN app, so each device either sets a Wi-Fi
 * proxy (first QR code: the setup page) or, for every app including those that ignore the proxy,
 * runs a VPN app pointed at this phone's SOCKS5 port (second QR code: the server link).
 */
class HotspotActivity : BaseComponentActivity() {

    private val viewModel: HotspotViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            // Picks up the hotspot being switched on in Android settings while we were away.
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.refresh()
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        HotspotScreen(
            viewModel = viewModel,
            onBackClick = { finish() },
            onOpenHotspotSettings = { openHotspotSettings() },
            onOpenTether = { startActivity(Intent(this, TetherActivity::class.java)) }
        )
    }

    private fun openHotspotSettings() {
        val candidates = listOf(
            Intent("android.settings.TETHER_SETTINGS"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // this settings screen does not exist on the device; try the next one
            }
        }
    }
}

@Composable
fun HotspotScreen(
    viewModel: HotspotViewModel,
    onBackClick: () -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onOpenTether: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_tim3_hotspot),
                onBackClick = onBackClick
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
        ) {
            SettingsSwitchItem(
                title = stringResource(R.string.tim3_hotspot_switch_title),
                summary = stringResource(R.string.tim3_hotspot_switch_summary),
                checked = state.sharing,
                onCheckedChange = { enabled ->
                    // Applies at once if the VPN is running; otherwise it applies on the next connect.
                    scope.launch {
                        if (!viewModel.setSharing(enabled)) viewModel.toastError(R.string.tim3_toast_setting_not_saved)
                    }
                }
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_settings_24dp),
                title = stringResource(R.string.tim3_hotspot_open_settings),
                subtitle = stringResource(R.string.tim3_hotspot_open_settings_summary),
                onClick = onOpenHotspotSettings
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_widget_hotspot_24dp),
                title = stringResource(R.string.tim3_tether_title),
                subtitle = stringResource(R.string.tim3_tether_entry_summary),
                onClick = onOpenTether
            )
            AppDivider()

            if (state.loadFailed) {
                HotspotText(stringResource(R.string.tim3_hotspot_load_failed))
            }
            if (state.sharing) {
                if (state.entries.isEmpty() && !state.loading) {
                    HotspotText(stringResource(R.string.tim3_hotspot_no_address))
                }
                state.entries.forEach { entry ->
                    key(entry.ip) {
                        HotspotText(
                            stringResource(
                                R.string.tim3_hotspot_address_block,
                                entry.interfaceName,
                                entry.ip,
                                state.proxyPort,
                                entry.pageUrl
                            )
                        )
                        HotspotQr(entry.pageQr)
                        HotspotText(
                            stringResource(R.string.tim3_hotspot_all_apps_block, entry.ip, state.proxyPort)
                        )
                        HotspotText(
                            if (state.passwordSet) {
                                stringResource(R.string.tim3_hotspot_login, state.username.orEmpty(), state.password.orEmpty())
                            } else {
                                stringResource(R.string.tim3_hotspot_no_login)
                            }
                        )
                        HotspotQr(entry.socksQr)
                        HotspotText(
                            stringResource(R.string.tim3_hotspot_ios_block, entry.ip, state.proxyPort)
                        )
                        HotspotQr(entry.iosQr)
                        AppDivider()
                    }
                }
                if (state.entries.isNotEmpty()) {
                    HotspotText(
                        stringResource(
                            R.string.tim3_hotspot_name_block,
                            HotspotNameResponder.NAME,
                            state.proxyPort,
                            "http://${HotspotNameResponder.NAME}:${state.infoPort}/"
                        )
                    )
                }
                SettingsMenuItem(
                    icon = painterResource(R.drawable.ic_restore_24dp),
                    title = stringResource(R.string.tim3_hotspot_refresh),
                    onClick = { scope.launch { viewModel.refresh() } }
                )
                HotspotText(
                    stringResource(
                        if (state.passwordSet) R.string.tim3_hotspot_password_on else R.string.tim3_hotspot_password_off
                    )
                )
            }
            HotspotText(stringResource(R.string.tim3_hotspot_notes))
            NavigationBarsSpacer()
        }
    }
}

/** The code only repeats the text printed above it, so it has no accessible name of its own. */
@Composable
private fun HotspotQr(qr: Bitmap?) {
    if (qr == null) return
    val image = remember(qr) { qr.asImageBitmap() }
    Image(
        bitmap = image,
        contentDescription = null,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .size(200.dp)
            .background(Color.White)
            .padding(8.dp)
    )
}

@Composable
private fun HotspotText(text: String) {
    SelectionContainer {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}
