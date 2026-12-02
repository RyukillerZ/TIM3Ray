package com.v2ray.ang.ui

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.HotspotShareServer
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.receiver.HotspotWidgetProvider
import com.v2ray.ang.util.LogUtil

/**
 * What the Hotspot screen reads and changes. An interface so [HotspotViewModel] can be tested on
 * the JVM without MMKV, network interfaces or the VPN service.
 * Implementations may block; the ViewModel calls them on Dispatchers.IO.
 */
interface HotspotPrefs {
    fun isSharing(): Boolean
    fun setSharing(enabled: Boolean)
    fun proxyPort(): Int
    fun infoPort(): Int

    /** SOCKS login, or null when the proxy has no password. */
    fun username(): String?
    fun password(): String?

    /** IPv4 addresses other devices can reach this phone on, hotspot interfaces first. */
    fun localAddresses(): List<HotspotShareServer.LanAddress>

    /** Name the shared server gets in the other device's app. */
    fun linkName(): String

    /** Restarts a running VPN so the proxy listens on the new address; nothing happens when it is off. */
    fun restartService()

    /** Redraws the home-screen Hotspot widgets from the stored sharing choice. */
    fun refreshWidgets()

    /** Logs a recoverable failure; [operation] names what failed and holds no secret. */
    fun logFailure(operation: String, error: Exception)
}

/** Persists through [SettingsManager] and restarts the daemon through [LauncherManager]. */
class DefaultHotspotPrefs(private val application: Application) : HotspotPrefs {
    override fun isSharing() = SettingsManager.isProxySharing()
    override fun setSharing(enabled: Boolean) = SettingsManager.setProxySharing(enabled)
    override fun proxyPort() = SettingsManager.getSocksPort()
    override fun infoPort() = SettingsManager.getHotspotInfoPort()
    override fun username() = SettingsManager.getSocksUsername()
    override fun password() = SettingsManager.getSocksPassword()
    override fun localAddresses() = HotspotShareServer.localAddresses()
    override fun linkName(): String = application.getString(R.string.tim3_hotspot_link_name)
    override fun restartService() = LauncherManager.restartService(application)
    override fun refreshWidgets() = HotspotWidgetProvider.refresh(application)

    override fun logFailure(operation: String, error: Exception) {
        LogUtil.e(AppConfig.TAG, "Hotspot: failed to $operation (component=tim3-hotspot)", error)
    }
}
