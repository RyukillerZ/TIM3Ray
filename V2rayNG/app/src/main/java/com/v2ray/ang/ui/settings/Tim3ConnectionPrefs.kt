package com.v2ray.ang.ui.settings

import android.app.Application
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil

/**
 * TIM3Ray connection options on the Settings screen (auto-reconnect, hidden notification,
 * Shopee without VPN).
 * An interface so [SettingsViewModel] can be tested on the JVM without MMKV or Android services.
 * Implementations may block; the ViewModel calls them on Dispatchers.IO.
 */
interface Tim3ConnectionPrefs {
    fun isAutoReconnectEnabled(): Boolean
    fun setAutoReconnectEnabled(enabled: Boolean)
    fun isNotificationHidden(): Boolean
    fun setNotificationHidden(hidden: Boolean)
    fun isShopeeDirect(): Boolean
    fun setShopeeDirect(enabled: Boolean)

    /** Whether Android shows nothing on the hidden channel: that channel or all app notifications are off. */
    fun isHiddenChannelOff(): Boolean

    /** Tells a running VPN daemon to re-read these options; nothing happens when the VPN is off. */
    fun notifyDaemon()

    /** Restarts a running VPN so a routing change takes effect; nothing happens when the VPN is off. */
    fun restartVpn()

    /** Logs a recoverable failure; [operation] names what failed and holds no secret. */
    fun logFailure(operation: String, error: Exception)
}

/** Persists through [SettingsManager] and reaches the daemon through [MessageHelper]. */
class DefaultTim3ConnectionPrefs(private val application: Application) : Tim3ConnectionPrefs {
    override fun isAutoReconnectEnabled() = SettingsManager.isAutoReconnectEnabled()
    override fun setAutoReconnectEnabled(enabled: Boolean) = SettingsManager.setAutoReconnectEnabled(enabled)
    override fun isNotificationHidden() = SettingsManager.isNotificationHidden()
    override fun setNotificationHidden(hidden: Boolean) = SettingsManager.setNotificationHidden(hidden)
    override fun isShopeeDirect() = SettingsManager.isShopeeDirect()
    override fun setShopeeDirect(enabled: Boolean) = SettingsManager.setShopeeDirect(enabled)

    override fun isHiddenChannelOff(): Boolean {
        val compat = NotificationManagerCompat.from(application)
        if (!compat.areNotificationsEnabled()) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val channel = compat.getNotificationChannel(AppConfig.TIM3_HIDDEN_CHANNEL_ID) ?: return false
        return channel.importance == NotificationManager.IMPORTANCE_NONE
    }

    override fun notifyDaemon() {
        MessageHelper.sendMsg2Service(application, AppConfig.MSG_TIM3_SETTINGS_CHANGED, "")
    }

    override fun restartVpn() {
        LauncherManager.restartService(application)
    }

    override fun logFailure(operation: String, error: Exception) {
        LogUtil.e(AppConfig.TAG, "Settings: failed to $operation (component=tim3-connection)", error)
    }
}
