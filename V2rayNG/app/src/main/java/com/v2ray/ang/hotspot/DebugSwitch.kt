package com.v2ray.ang.hotspot

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil

/**
 * USB debugging. The built-in starter needs it for as long as the hotspot is on, and bank apps refuse to
 * run with it, so it goes on with the hotspot and off again after it.
 *
 * The shell user grants TIM3Ray the right to change it once, during the setup ([EmbeddedBootstrap]).
 *
 * Never decide anything by what these settings read as: since its September 2026 update Android 17 tells
 * every app "0", whatever they are. Some of its versions also refuse the change itself (MANAGE_DEBUGGING,
 * which no app can hold). Then the shell user still turns it off, and turning it on is up to the user.
 */
internal object DebugSwitch {

    const val WIRELESS = "adb_wifi_enabled" // Settings.Global.ADB_WIFI_ENABLED is hidden

    /** For the shell user. USB first: adbd ends this command once both are off. */
    const val SHELL_OFF = "settings put global ${Settings.Global.ADB_ENABLED} 0; settings put global $WIRELESS 0"

    private fun isAllowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** @return whether Android let TIM3Ray turn USB debugging on. */
    fun turnOn(context: Context): Boolean {
        // Before the change: if the app dies right after it, the next start still knows.
        remember(context)
        val isDone = isAllowed(context) && write(context, Settings.Global.ADB_ENABLED, 1)
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_DEBUG_REFUSED, !isDone)
        return isDone
    }

    /** Android 17 no longer lets apps do this; Android then leaves it off and the user has to. */
    fun turnOnWireless(context: Context): Boolean {
        if (!isAllowed(context)) return false
        remember(context)
        return write(context, WIRELESS, 1)
    }

    /** Ends every process that was started through it, the hotspot helper included: call it last. */
    fun turnOff(context: Context) {
        if (!isAllowed(context)) return
        write(context, WIRELESS, 0) // refused on Android 17, where the shell user has done it already
        if (write(context, Settings.Global.ADB_ENABLED, 0)) {
            MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, 0)
        }
    }

    /** What a restart of the phone, or an update of the app ([isUpdate]), left on in the middle of sharing. */
    fun turnOffLeftover(context: Context, isUpdate: Boolean) {
        val since = MmkvManager.decodeSettingsInt(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, 0)
        if (!isKept() && isLeftover(since, bootCount(context), isUpdate)) turnOff(context)
    }

    /** [since]: the boot in which it went on, 0 if off. In the same boot the hotspot may just be on. */
    fun isLeftover(since: Int, boot: Int, isUpdate: Boolean): Boolean = since != 0 && (isUpdate || since != boot)

    /** At the last try Android did not let TIM3Ray turn USB debugging on: the user has to. */
    fun isRefused(): Boolean = MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_DEBUG_REFUSED, false)

    /** The user's choice to leave USB debugging on between hotspots, only where Android refuses. */
    fun isKept(): Boolean = isRefused() && MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_DEBUG_KEEP, false)

    /** Counts the restarts of the phone; 0 when unknown. */
    fun bootCount(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun remember(context: Context) =
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, bootCount(context).coerceAtLeast(1))

    /** Without looking first. Writing the value a setting already has changes nothing on the phone. */
    private fun write(context: Context, name: String, value: Int): Boolean = try {
        if (TestSwitches.isDebuggingRefused()) throw SecurityException("refused by the test")
        Settings.Global.putInt(context.contentResolver, name, value)
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "Hotspot: could not set $name to $value (component=tim3-embedded)", e)
        false
    }
}
