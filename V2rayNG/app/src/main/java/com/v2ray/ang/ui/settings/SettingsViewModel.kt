package com.v2ray.ang.ui.settings

import android.app.Application
import android.content.Intent
import android.provider.Settings
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.root.RootManager
import com.v2ray.ang.ui.base.BaseViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

class SettingsViewModel @JvmOverloads constructor(
    application: Application,
    private val tim3Prefs: Tim3ConnectionPrefs = DefaultTim3ConnectionPrefs(application),
) : BaseViewModel(application) {

    /** TIM3Ray connection options. Defaults show until [refreshTim3Connection] has read the stored values. */
    data class Tim3ConnectionState(
        val autoReconnect: Boolean = AppConfig.DEFAULT_TIM3_AUTO_RECONNECT,
        val hideNotification: Boolean = AppConfig.DEFAULT_TIM3_HIDE_NOTIFICATION,
        /** Whether Android already shows nothing on the hidden channel. */
        val hiddenChannelOff: Boolean = false,
        val shopeeDirect: Boolean = AppConfig.DEFAULT_TIM3_SHOPEE_DIRECT,
    )

    private val _tim3Connection = MutableStateFlow(Tim3ConnectionState())
    val tim3Connection = _tim3Connection.asStateFlow()

    /** Reads the stored options and the hidden channel's state, e.g. after returning from Android settings. */
    suspend fun refreshTim3Connection() {
        _tim3Connection.value = withContext(Dispatchers.IO) {
            Tim3ConnectionState(
                autoReconnect = tim3Prefs.isAutoReconnectEnabled(),
                hideNotification = tim3Prefs.isNotificationHidden(),
                hiddenChannelOff = tim3Prefs.isHiddenChannelOff(),
                shopeeDirect = tim3Prefs.isShopeeDirect(),
            )
        }
    }

    /** @return false if the option was not saved; the shown state then keeps the stored value. */
    suspend fun setAutoReconnect(enabled: Boolean): Boolean =
        saveTim3Option("save auto-reconnect", { tim3Prefs.setAutoReconnectEnabled(enabled) }) {
            it.copy(autoReconnect = enabled)
        }

    /**
     * A running VPN reposts its notification on the matching channel right away.
     * @return false if the option was not saved; the shown state then keeps the stored value.
     */
    suspend fun setHideNotification(hidden: Boolean): Boolean =
        saveTim3Option("save hide-notification", { tim3Prefs.setNotificationHidden(hidden) }) {
            it.copy(hideNotification = hidden)
        }

    /**
     * A routing change: a running VPN restarts so Shopee moves on or off the VPN right away.
     * @return false if the option was not saved; the shown state then keeps the stored value.
     */
    suspend fun setShopeeDirect(enabled: Boolean): Boolean =
        saveTim3Option(
            operation = "save shopee-direct",
            write = { tim3Prefs.setShopeeDirect(enabled) },
            afterSave = { tim3Prefs.restartVpn() },
            afterSaveName = "restart VPN",
            apply = { it.copy(shopeeDirect = enabled) },
        )

    private suspend fun saveTim3Option(
        operation: String,
        write: () -> Unit,
        afterSave: () -> Unit = { tim3Prefs.notifyDaemon() },
        afterSaveName: String = "notify daemon",
        apply: (Tim3ConnectionState) -> Tim3ConnectionState,
    ): Boolean {
        val saved = withContext(Dispatchers.IO) {
            try {
                write()
                true
            } catch (e: Exception) {
                tim3Prefs.logFailure(operation, e)
                false
            }
        }
        if (!saved) return false
        _tim3Connection.update(apply)
        withContext(Dispatchers.IO) {
            try {
                afterSave()
            } catch (e: Exception) {
                // Saved anyway; a running VPN picks the value up on its next start.
                tim3Prefs.logFailure("$afterSaveName after $operation", e)
            }
        }
        return true
    }

    private val _systemVpnSettingsAvailable = MutableStateFlow(false)
    val systemVpnSettingsAvailable = _systemVpnSettingsAvailable.asStateFlow()

    suspend fun refreshSystemVpnSettingsAvailability() {
        _systemVpnSettingsAvailable.value = withContext(Dispatchers.IO) {
            // Android exposes the VPN page, not a direct link to the Always-on VPN switch.
            Intent(Settings.ACTION_VPN_SETTINGS).resolveActivity(getApplication<Application>().packageManager) != null
        }
    }

    /**
     * Checks for root access and requests it if necessary.
     * Updates [isLoading] during the process.
     */
    fun checkAndRequestRoot(onSuccess: () -> Unit) {
        launchLoading {
            val hasRoot = withContext(Dispatchers.IO) {
                RootManager.refresh()
            }
            if (hasRoot) {
                onSuccess()
            } else {
                toastError(R.string.toast_root_required)
            }
        }
    }

    /**
     * Validates if the given string is a valid observatory duration.
     * Shows error toast if invalid.
     * @return The trimmed value if valid, null otherwise.
     */
    fun validateObservatoryDuration(value: String): String? {
        val duration = value.trim()
        return if (AppConfig.OBSERVATORY_DURATION_PATTERN.matches(duration)) {
            duration
        } else {
            toastError(R.string.toast_invalid_observatory_duration)
            null
        }
    }

    /**
     * Validates if the given string is a valid observatory sampling value.
     * Shows error toast if invalid.
     * @return The value if valid, null otherwise.
     */
    fun validateObservatorySampling(value: String): String? {
        val sampling = value.trim().toIntOrNull()?.takeIf { it > 0 }
        return if (sampling != null) {
            sampling.toString()
        } else {
            toastError(R.string.toast_invalid_observatory_sampling)
            null
        }
    }
}
