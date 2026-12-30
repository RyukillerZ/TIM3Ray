package com.v2ray.ang.ui

import android.app.Application
import android.os.Build
import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.hotspot.PerAppVpnRules
import com.v2ray.ang.hotspot.EmbeddedBootstrap
import com.v2ray.ang.hotspot.ShizukuGate
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherCenter
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherService
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.flow.Flow

/**
 * What the "Hotspot without setup" screen reads and does. An interface so [TetherViewModel] can be
 * tested on the JVM. [savedMode], [saveMode], [prepareFullVpn] and [traffic] may block.
 */
interface TetherGateway {
    /** Android 13+ has everything this needs. */
    val isSupported: Boolean
    val sharing: Flow<TetherCenter.Sharing>
    val shizuku: Flow<ShizukuState>

    fun savedMode(): TetherMode
    fun saveMode(mode: TetherMode)

    /** Lets the VPN take the hotspot helper in. Restarts a running VPN, but only if its app list needs it. */
    fun prepareFullVpn()
    fun resolveShizuku()

    /** Transport: built-in starter (no Shizuku app) vs the external Shizuku app. */
    fun isEmbedded(): Boolean
    fun setEmbedded(embedded: Boolean)

    /** Built-in starter needs the device paired once over wireless debugging. */
    fun isPaired(): Boolean

    /** Pairs with the phone using the six-digit code; null on success, else a short reason. */
    suspend fun pair(code: String): String?

    fun start(mode: TetherMode)
    fun stop()

    /** Bytes from and to the devices, or null when nothing is shared. */
    fun traffic(): LongArray?
    fun logFailure(operation: String, error: Exception)
}

class DefaultTetherGateway(private val application: Application) : TetherGateway {
    override val isSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    override val sharing = TetherCenter.sharing
    override val shizuku = ShizukuGate.states(application)

    override fun savedMode(): TetherMode =
        TetherMode.entries.firstOrNull { it.name == MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_TETHER_MODE) }
            ?: TetherMode.VPN

    override fun saveMode(mode: TetherMode) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_MODE, mode.name)
    }

    override fun prepareFullVpn() {
        val isUsed = MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_TETHER_VPN_USED, false)
        if (isUsed) return
        val needsRestart = PerAppVpnRules.needsRestart(
            isPerAppOn = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY),
            apps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty(),
            isBypassList = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS),
            usesFullVpnHotspot = false,
        )
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_VPN_USED, true)
        if (needsRestart) LauncherManager.restartService(application)
    }

    override fun resolveShizuku() = ShizukuGate.resolve(application)
    override fun isEmbedded(): Boolean = com.v2ray.ang.hotspot.EmbeddedTest.isManual() || MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_TETHER_EMBEDDED, false)

    override fun setEmbedded(embedded: Boolean) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_EMBEDDED, embedded)
    }

    override fun isPaired(): Boolean = com.v2ray.ang.hotspot.EmbeddedTest.isManual() || MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_TETHER_PAIRED, false)

    override suspend fun pair(code: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "needs Android 11+"
        return when (val result = EmbeddedBootstrap.pair(application, code)) {
            EmbeddedBootstrap.Result.Started -> {
                MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_PAIRED, true)
                setEmbedded(true)
                null
            }
            is EmbeddedBootstrap.Result.Failed -> result.detail
            EmbeddedBootstrap.Result.NeedsPairing -> "no pairing service found"
        }
    }

    override fun start(mode: TetherMode) = TetherService.start(application, mode, isEmbedded())
    override fun stop() = TetherService.stop(application)
    override fun traffic(): LongArray? = TetherCenter.traffic()

    override fun logFailure(operation: String, error: Exception) {
        LogUtil.e(AppConfig.TAG, "Hotspot: failed to $operation (component=tim3-tether)", error)
    }
}
