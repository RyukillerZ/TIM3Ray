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
 */
internal object DebugSwitch {

    private const val WIRELESS = "adb_wifi_enabled" // Settings.Global.ADB_WIFI_ENABLED is hidden

    fun isAllowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** @return whether USB debugging is on, or on its way. */
    fun turnOn(context: Context): Boolean {
        if (!isAllowed(context)) return false
        // Before the change: if the app dies right after it, the next start still knows.
        remember(context)
        return write(context, Settings.Global.ADB_ENABLED, 1)
    }

    /** Android 17 no longer lets apps do this; Android then leaves it off and the user has to. */
    fun turnOnWireless(context: Context): Boolean {
        if (!isAllowed(context)) return false
        remember(context)
        return write(context, WIRELESS, 1)
    }

    fun turnOffWireless(context: Context) {
        if (isAllowed(context)) write(context, WIRELESS, 0)
    }

    /** Ends every process that was started through it, the hotspot helper included: call it last. */
    fun turnOff(context: Context) {
        if (!isAllowed(context)) return
        val isWirelessOff = write(context, WIRELESS, 0)
        val isUsbOff = write(context, Settings.Global.ADB_ENABLED, 0)
        if (isWirelessOff && isUsbOff) MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, 0)
    }

    /** What a restart of the phone, or an update of the app ([isUpdate]), left on in the middle of sharing. */
    fun turnOffLeftover(context: Context, isUpdate: Boolean) {
        val since = MmkvManager.decodeSettingsInt(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, 0)
        if (isLeftover(since, bootCount(context), isUpdate)) turnOff(context)
    }

    /** [since]: the boot in which it went on, 0 if off. In the same boot the hotspot may just be on. */
    fun isLeftover(since: Int, boot: Int, isUpdate: Boolean): Boolean = since != 0 && (isUpdate || since != boot)

    /** Counts the restarts of the phone; 0 when unknown. */
    fun bootCount(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun remember(context: Context) =
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_DEBUG_ON, bootCount(context).coerceAtLeast(1))

    private fun write(context: Context, name: String, value: Int): Boolean = try {
        val resolver = context.contentResolver
        if (Settings.Global.getInt(resolver, name, 0) != value) Settings.Global.putInt(resolver, name, value)
        true
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "Hotspot: could not set $name to $value (component=tim3-embedded)", e)
        false
    }
}
