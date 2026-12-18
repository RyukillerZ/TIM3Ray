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
 * TIM3Ray auto-switch screen: the on/off switch, the probe time and the ordered list of configs.
 * List entries are identified by their config fingerprint (see [AutoSwitchPolicy]); a picked
 * config is identified by its GUID only until it is added.
 */
class AutoSwitchViewModel @JvmOverloads constructor(
    application: Application,
    private val store: AutoSwitchStore = DefaultAutoSwitchStore(application),
) : AndroidViewModel(application) {

    /** A config in the user's list; [guid] is null when no saved config matches any more. */
    data class Item(val fingerprint: String, val guid: String?, val name: String, val type: String)

    /** A saved config the user can add; [inList] when it is already in the list. */
    data class Candidate(val guid: String, val fingerprint: String, val name: String, val type: String, val inList: Boolean)

    data class UiState(
        val loading: Boolean = true,
        val enabled: Boolean = false,
        val timeoutS: Int = AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
        val items: List<Item> = emptyList(),
        val candidates: List<Candidate> = emptyList(),
    ) {
        /** Entries whose config is no longer saved (a seller changed the server). */
        val missing: Int get() = items.count { it.guid == null }

        /** Auto-switch needs at least two configs that still exist. */
        val enoughConfigs: Boolean get() = items.count { it.guid != null } >= 2
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** Reads the options and saved configs. */
    suspend fun refresh() {
        _state.value = withContext(Dispatchers.IO) {
            try {
                build(store.isEnabled(), store.timeoutS(), store.order(), store.profiles())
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

    /** Appends the configs with these [guids], in the given order, skipping ones already listed. */
    suspend fun add(guids: List<String>): Boolean {
        val current = _state.value
        val byGuid = current.candidates.associateBy { it.guid }
        val order = current.items.map { it.fingerprint }.toMutableList()
        guids.mapNotNull { byGuid[it]?.fingerprint }.forEach { if (it !in order) order += it }
        if (order.size == current.items.size) return true
        return saveOrder(order, "add configs to auto-switch")
    }

    /** Moves the entry [fingerprint] one place up ([up]) or down; no-op at either end. */
    suspend fun move(fingerprint: String, up: Boolean): Boolean {
        val order = _state.value.items.map { it.fingerprint }.toMutableList()
        val from = order.indexOf(fingerprint)
        if (from < 0) return false
        val to = if (up) from - 1 else from + 1
        if (to !in order.indices) return true
        order.add(to, order.removeAt(from))
        return saveOrder(order, "reorder auto-switch")
    }

    suspend fun remove(fingerprint: String): Boolean {
        val order = _state.value.items.map { it.fingerprint }
        if (fingerprint !in order) return false
        return saveOrder(order - fingerprint, "remove a config from auto-switch")
    }

    /** Drops every entry whose config is no longer saved. */
    suspend fun removeMissing(): Boolean {
        val items = _state.value.items
        if (items.none { it.guid == null }) return true
        return saveOrder(items.filter { it.guid != null }.map { it.fingerprint }, "remove missing auto-switch configs")
    }

    private suspend fun saveOrder(order: List<String>, operation: String): Boolean = save(operation) {
        store.setOrder(order)
        val s = _state.value
        _state.value = build(s.enabled, s.timeoutS, order, store.profiles())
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
        /** Builds the screen state: the list resolved against the saved configs, and what can be added. */
        fun build(enabled: Boolean, timeoutS: Int, order: List<String>, profiles: List<Pair<String, ProfileItem>>): UiState {
            val withFp = profiles.mapNotNull { (guid, p) -> AutoSwitchPolicy.fingerprint(p)?.let { Triple(guid, p, it) } }
            val used = HashSet<String>()
            val items = order.distinct().map { fp ->
                val match = withFp.firstOrNull { it.third == fp && it.first !in used }
                if (match == null) {
                    Item(fp, null, "", "")
                } else {
                    used += match.first
                    Item(fp, match.first, match.second.remarks, match.second.configType.name)
                }
            }
            val listed = items.map { it.fingerprint }.toSet()
            val candidates = withFp.map { (guid, p, fp) -> Candidate(guid, fp, p.remarks, p.configType.name, fp in listed) }
            return UiState(
                loading = false,
                enabled = enabled,
                timeoutS = timeoutS.takeIf { it in AutoSwitchPolicy.TIMEOUT_CHOICES_S } ?: AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
                items = items,
                candidates = candidates,
            )
        }
    }
}
