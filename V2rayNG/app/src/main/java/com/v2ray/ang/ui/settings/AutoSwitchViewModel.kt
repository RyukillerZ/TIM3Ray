package com.v2ray.ang.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.dto.entities.ProfileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * TIM3Ray auto-switch screen: the on/off switch, the probe time, the main config (the one selected
 * on the main screen, shown only) and one backup. The backup is stored by its config fingerprint
 * (see [AutoSwitchPolicy]); a picked config is identified by its GUID until it is saved.
 */
class AutoSwitchViewModel @JvmOverloads constructor(
    application: Application,
    private val store: AutoSwitchStore = DefaultAutoSwitchStore(application),
) : AndroidViewModel(application) {

    /** A saved config: [fingerprint] identifies it across subscription updates. */
    data class Item(val guid: String, val fingerprint: String, val name: String, val type: String)

    data class UiState(
        val loading: Boolean = true,
        val enabled: Boolean = false,
        val timeoutS: Int = AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
        /** The config selected on the main screen; null when none is selected or it cannot take part. */
        val primary: Item? = null,
        /** The saved backup, resolved to a saved config. */
        val backup: Item? = null,
        /** A backup was saved but no config matches it any more (a seller changed the server). */
        val backupMissing: Boolean = false,
        /** Configs that can be chosen as the backup (not the main one; no SOCKS/HTTP). */
        val candidates: List<Item> = emptyList(),
    ) {
        /** Auto-switch has something to switch between. */
        val ready: Boolean get() = primary != null && backup != null
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** Reads the options, the selected config and the saved configs. */
    suspend fun refresh() {
        _state.value = withContext(Dispatchers.IO) {
            try {
                build(store.isEnabled(), store.timeoutS(), store.order(), store.selectedGuid(), store.profiles())
            } catch (e: Exception) {
                store.logFailure("read the auto-switch options", e)
                UiState(loading = false)
            }
        }
    }

    /** Switches auto-switch on or off. Returns false when it could not be saved. */
    suspend fun setEnabled(enabled: Boolean): Boolean = save("save the auto-switch switch") {
        store.setEnabled(enabled)
        _state.value = _state.value.copy(enabled = enabled)
    }

    /** Sets the probe time; only the offered choices are accepted. */
    suspend fun setTimeout(seconds: Int): Boolean {
        if (seconds !in AutoSwitchPolicy.TIMEOUT_CHOICES_S) return false
        return save("save the auto-switch time") {
            store.setTimeoutS(seconds)
            _state.value = _state.value.copy(timeoutS = seconds)
        }
    }

    /** Makes the offered config [guid] the backup, replacing any earlier list. */
    suspend fun setBackup(guid: String): Boolean {
        val pick = _state.value.candidates.firstOrNull { it.guid == guid } ?: return false
        return saveBackup(listOf(pick.fingerprint), "choose the auto-switch backup")
    }

    /** Removes the backup (auto-switch then has nothing to switch to). */
    suspend fun clearBackup(): Boolean = saveBackup(emptyList(), "remove the auto-switch backup")

    private suspend fun saveBackup(order: List<String>, operation: String): Boolean = save(operation) {
        store.setOrder(order)
        val s = _state.value
        _state.value = build(s.enabled, s.timeoutS, order, store.selectedGuid(), store.profiles())
    }

    private suspend fun save(operation: String, block: () -> Unit): Boolean = withContext(Dispatchers.IO) {
        try {
            block()
            store.notifyDaemon()
            true
        } catch (e: Exception) {
            store.logFailure(operation, e)
            false
        }
    }

    companion object {
        /** Builds the screen state from the saved list, the selected config and the saved configs. */
        fun build(
            enabled: Boolean,
            timeoutS: Int,
            order: List<String>,
            selectedGuid: String?,
            profiles: List<Pair<String, ProfileItem>>,
        ): UiState {
            val items = profiles.mapNotNull { (guid, p) ->
                AutoSwitchPolicy.fingerprint(p)?.let { Item(guid, it, p.remarks, p.configType.name) }
            }
            val primary = items.firstOrNull { it.guid == selectedGuid }
            // The same choice the VPN makes (AutoSwitchPolicy.pair): the first saved entry still
            // matching a config that is not the main one; a 1.0.2 list of several works too.
            val backupGuid = AutoSwitchPolicy.resolve(order, profiles).entries
                .firstOrNull { it.fingerprint != primary?.fingerprint }?.guid
            val backup = items.firstOrNull { it.guid == backupGuid }
            return UiState(
                loading = false,
                enabled = enabled,
                timeoutS = timeoutS.takeIf { it in AutoSwitchPolicy.TIMEOUT_CHOICES_S } ?: AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
                primary = primary,
                backup = backup,
                backupMissing = backup == null && order.any { it != primary?.fingerprint },
                candidates = items.filter { it.fingerprint != primary?.fingerprint },
            )
        }
    }
}
