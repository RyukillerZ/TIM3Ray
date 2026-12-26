package com.v2ray.ang.ui.settings

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil

/**
 * TIM3Ray auto-switch options for [AutoSwitchViewModel]. An interface so the ViewModel is tested on
 * the JVM without MMKV; implementations may block and are called on Dispatchers.IO.
 */
interface AutoSwitchStore {
    fun isEnabled(): Boolean
    fun setEnabled(enabled: Boolean)
    fun timeoutS(): Int
    fun setTimeoutS(seconds: Int)

    /** The saved list as config fingerprints: the backups, in the order they are tried (see [AutoSwitchPolicy.chain]). */
    fun order(): List<String>
    fun setOrder(fingerprints: List<String>)

    /** Every saved config as (GUID, profile), in the main list's order. */
    fun profiles(): List<Pair<String, ProfileItem>>

    /** GUID of the config selected on the main screen (auto-switch's main config), if any. */
    fun selectedGuid(): String?

    /** Every group as (ID, name), in the main screen's tab order. */
    fun groups(): List<Pair<String, String>>

    /** Tells a running VPN daemon to re-read the options; nothing happens when the VPN is off. */
    fun notifyDaemon()

    /** Logs a recoverable failure; [operation] names what failed and holds no secret. */
    fun logFailure(operation: String, error: Exception)
}

/** Persists through [SettingsManager] and reaches the daemon through [MessageHelper]. */
class DefaultAutoSwitchStore(private val application: Application) : AutoSwitchStore {
    override fun isEnabled() = SettingsManager.isAutoSwitchEnabled()
    override fun setEnabled(enabled: Boolean) = SettingsManager.setAutoSwitchEnabled(enabled)
    override fun timeoutS() = SettingsManager.getAutoSwitchTimeoutS()
    override fun setTimeoutS(seconds: Int) = SettingsManager.setAutoSwitchTimeoutS(seconds)
    override fun order() = SettingsManager.getAutoSwitchOrder()
    override fun setOrder(fingerprints: List<String>) = SettingsManager.setAutoSwitchOrder(fingerprints)

    override fun profiles(): List<Pair<String, ProfileItem>> =
        MmkvManager.decodeAllServerList().mapNotNull { guid -> MmkvManager.decodeServerConfig(guid)?.let { guid to it } }

    override fun selectedGuid(): String? = MmkvManager.getSelectServer()

    override fun groups(): List<Pair<String, String>> =
        MmkvManager.decodeSubscriptions().map { it.guid to it.subscription.remarks }

    override fun notifyDaemon() {
        MessageHelper.sendMsg2Service(application, AppConfig.MSG_TIM3_SETTINGS_CHANGED, "")
    }

    override fun logFailure(operation: String, error: Exception) {
        LogUtil.e(AppConfig.TAG, "AutoSwitch: failed to $operation (component=tim3-auto-switch)", error)
    }
}
