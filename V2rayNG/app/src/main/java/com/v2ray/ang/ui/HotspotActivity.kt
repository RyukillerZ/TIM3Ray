package com.v2ray.ang.ui

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.HotspotShareServer
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.base.BaseComponentActivity
import com.v2ray.ang.ui.compose.AppDivider
import com.v2ray.ang.ui.compose.AppTopBar
import com.v2ray.ang.ui.compose.NavigationBarsSpacer
import com.v2ray.ang.ui.compose.SettingsMenuItem
import com.v2ray.ang.ui.compose.SettingsSwitchItem
import com.v2ray.ang.util.QRCodeDecoder

/**
 * TIM3Ray Hotspot mode: share the VPN with devices on the phone's hotspot through the local proxy.
 * Android does not send hotspot traffic through a VPN app, so each device sets a Wi-Fi proxy
 * (scan the QR code and follow the page that opens).
 */
class HotspotActivity : BaseComponentActivity() {

    @Composable
    override fun ScreenContent() {
        HotspotScreen(
            onBackClick = { finish() },
            onOpenHotspotSettings = { openHotspotSettings() }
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
    onBackClick: () -> Unit,
    onOpenHotspotSettings: () -> Unit
) {
    val context = LocalContext.current
    var sharing by remember { mutableStateOf(SettingsManager.isProxySharing()) }
    var addresses by remember { mutableStateOf(HotspotShareServer.localAddresses()) }
    val proxyPort = SettingsManager.getSocksPort()
    val infoPort = SettingsManager.getHotspotInfoPort()
    val passwordSet = SettingsManager.getSocksUsername() != null && SettingsManager.getSocksPassword() != null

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
                checked = sharing,
                onCheckedChange = { enabled ->
                    sharing = enabled
                    MmkvManager.encodeSettings(AppConfig.PREF_PROXY_SHARING, enabled)
                    // Applies at once if the VPN is running; otherwise it applies on the next connect.
                    LauncherManager.restartService(context)
                    addresses = HotspotShareServer.localAddresses()
                }
            )
            SettingsMenuItem(
                icon = painterResource(R.drawable.ic_settings_24dp),
                title = stringResource(R.string.tim3_hotspot_open_settings),
                subtitle = stringResource(R.string.tim3_hotspot_open_settings_summary),
                onClick = onOpenHotspotSettings
            )
            AppDivider()

            if (sharing) {
                if (addresses.isEmpty()) {
                    HotspotText(stringResource(R.string.tim3_hotspot_no_address))
                }
                addresses.forEach { address ->
                    val pageUrl = "http://${address.ip}:$infoPort/"
                    HotspotText(
                        stringResource(R.string.tim3_hotspot_address_block, address.interfaceName, address.ip, proxyPort, pageUrl)
                    )
                    val qr = remember(pageUrl) { QRCodeDecoder.createQRCode(pageUrl, 512) }
                    if (qr != null) {
                        Image(
                            bitmap = qr.asImageBitmap(),
                            contentDescription = pageUrl,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .size(200.dp)
                                .background(Color.White)
                                .padding(8.dp)
                        )
                    }
                    AppDivider()
                }
                SettingsMenuItem(
                    icon = painterResource(R.drawable.ic_restore_24dp),
                    title = stringResource(R.string.tim3_hotspot_refresh),
                    onClick = { addresses = HotspotShareServer.localAddresses() }
                )
                HotspotText(
                    stringResource(
                        if (passwordSet) R.string.tim3_hotspot_password_on else R.string.tim3_hotspot_password_off
                    )
                )
            }
            HotspotText(stringResource(R.string.tim3_hotspot_notes))
            NavigationBarsSpacer()
        }
    }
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
