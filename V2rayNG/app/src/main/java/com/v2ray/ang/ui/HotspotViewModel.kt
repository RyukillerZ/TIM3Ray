package com.v2ray.ang.ui

import android.app.Application
import android.graphics.Bitmap
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.handler.HotspotShareServer
import com.v2ray.ang.ui.base.BaseViewModel
import com.v2ray.ang.util.Utils
import com.v2ray.ang.util.QRCodeDecoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * State and actions of the Hotspot screen.
 *
 * Each address the phone has on the hotspot gets two ways in for the other device:
 *  - the setup page (Wi-Fi proxy / PAC): only apps that honour the proxy setting use it;
 *  - a SOCKS5 server link for a VPN app on the other device ("all apps"), once in the v2rayNG
 *    format (TIM3Ray, v2rayNG) and once in Shadowrocket's format (iPhone): that app captures
 *    every app's TCP and UDP and sends it to this phone's SOCKS5 port, so apps that ignore
 *    the proxy setting (WhatsApp, Telegram, YouTube's QUIC, games) go through the VPN too.
 */
class HotspotViewModel @JvmOverloads constructor(
    application: Application,
    private val prefs: HotspotPrefs = DefaultHotspotPrefs(application),
    private val qrEncoder: (String) -> Bitmap? = { QRCodeDecoder.createQRCode(it, QR_SIZE) },
    /** Blocking reads and writes of settings and network interfaces. */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Building the links and encoding the QR codes. */
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : BaseViewModel(application) {

    /** One address of this phone that other devices can reach. [ip] is the stable key. */
    data class Entry(
        val interfaceName: String,
        val ip: String,
        val pageUrl: String,
        val socksLink: String,
        /** The same SOCKS5 server in Shadowrocket's own link format, for iPhone and iPad. */
        val iosLink: String,
        val pageQr: Bitmap? = null,
        val socksQr: Bitmap? = null,
        val iosQr: Bitmap? = null,
    )

    data class UiState(
        val loading: Boolean = true,
        val loadFailed: Boolean = false,
        val sharing: Boolean = false,
        val proxyPort: Int = 0,
        val infoPort: Int = 0,
        val username: String? = null,
        val password: String? = null,
        val entries: List<Entry> = emptyList(),
    ) {
        val passwordSet: Boolean get() = username != null && password != null
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** A newer refresh supersedes an older one that is still running. */
    private val refreshGeneration = AtomicInteger(0)

    private data class Snapshot(
        val sharing: Boolean,
        val proxyPort: Int,
        val infoPort: Int,
        val username: String?,
        val password: String?,
        val linkName: String,
        val addresses: List<HotspotShareServer.LanAddress>,
    )

    /** Reads the settings and the phone's addresses again, then redraws the codes. */
    suspend fun refresh() {
        val generation = refreshGeneration.incrementAndGet()
        val snapshot = withContext(ioDispatcher) {
            try {
                val sharing = prefs.isSharing()
                Snapshot(
                    sharing = sharing,
                    proxyPort = prefs.proxyPort(),
                    infoPort = prefs.infoPort(),
                    username = prefs.username(),
                    password = prefs.password(),
                    linkName = prefs.linkName(),
                    // Addresses are only shown while sharing, so skip the interface walk otherwise.
                    addresses = if (sharing) prefs.localAddresses() else emptyList(),
                )
            } catch (e: Exception) {
                prefs.logFailure("read hotspot settings", e)
                null
            }
        }
        if (snapshot == null) {
            if (generation == refreshGeneration.get()) {
                _state.update { it.copy(loading = false, loadFailed = true) }
            }
            return
        }
        val entries = withContext(cpuDispatcher) {
            snapshot.addresses.distinctBy { it.ip }.map { address ->
                val pageUrl = "http://${address.ip}:${snapshot.infoPort}/"
                val link = socksLink(address.ip, snapshot.proxyPort, snapshot.username, snapshot.password, snapshot.linkName)
                val iosLink = shadowrocketSocksLink(
                    address.ip, snapshot.proxyPort, snapshot.username, snapshot.password, snapshot.linkName
                )
                Entry(
                    interfaceName = address.interfaceName,
                    ip = address.ip,
                    pageUrl = pageUrl,
                    socksLink = link,
                    iosLink = iosLink,
                    pageQr = qrEncoder(pageUrl),
                    socksQr = qrEncoder(link),
                    iosQr = qrEncoder(iosLink),
                )
            }
        }
        if (generation != refreshGeneration.get()) return
        _state.value = UiState(
            loading = false,
            loadFailed = false,
            sharing = snapshot.sharing,
            proxyPort = snapshot.proxyPort,
            infoPort = snapshot.infoPort,
            username = snapshot.username,
            password = snapshot.password,
            entries = entries,
        )
    }

    /**
     * Saves the sharing switch and restarts a running VPN so it listens on the hotspot.
     * @return false if the choice was not saved; the shown state then keeps the stored value.
     */
    suspend fun setSharing(enabled: Boolean): Boolean {
        val saved = withContext(ioDispatcher) {
            try {
                prefs.setSharing(enabled)
                true
            } catch (e: Exception) {
                prefs.logFailure("save hotspot sharing", e)
                false
            }
        }
        if (!saved) return false
        _state.update { it.copy(sharing = enabled) }
        withContext(ioDispatcher) {
            try {
                prefs.refreshWidgets()
            } catch (e: Exception) {
                // The widget redraws itself on the next VPN start or stop.
                prefs.logFailure("refresh hotspot widget", e)
            }
            try {
                prefs.restartService()
            } catch (e: Exception) {
                // Saved anyway; the VPN applies it on its next start.
                prefs.logFailure("restart VPN after hotspot sharing change", e)
            }
        }
        refresh()
        return true
    }

    companion object {
        const val QR_SIZE = 512

        /**
         * SOCKS5 server link in the format TIM3Ray and v2rayNG import (scan or paste):
         * `socks://base64(user:pass)@host:port#name`. With no login the user info is empty.
         */
        fun socksLink(ip: String, port: Int, username: String?, password: String?, name: String): String {
            val profile = ProfileItem.create(EConfigType.SOCKS).apply {
                server = ip
                serverPort = port.toString()
                remarks = name
                if (username != null && password != null) {
                    this.username = username
                    this.password = password
                }
            }
            return EConfigType.SOCKS.protocolScheme + SocksFmt.toUri(profile)
        }

        /**
         * SOCKS5 server link in Shadowrocket's format: `socks://base64(user:pass@host:port)?method=auto#name`
         * (the whole user-and-address part is Base64, unlike the v2rayNG link). Format as built by
         * Xboard's Shadowrocket exporter (app/Protocols/Shadowrocket.php, buildSocks). With no login
         * the Base64 part is just `host:port`.
         */
        fun shadowrocketSocksLink(ip: String, port: Int, username: String?, password: String?, name: String): String {
            val login = if (username != null && password != null) "$username:$password@" else ""
            return EConfigType.SOCKS.protocolScheme + Utils.encode("$login$ip:$port") +
                "?method=auto#" + Utils.encodeURIComponent(name)
        }
    }
}
