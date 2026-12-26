package com.v2ray.ang.ui.settings

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.dto.entities.ProfileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * TIM3Ray auto-switch screen: the on/off switch, the probe time, the main config (the one selected
 * on the main screen, shown only) and the backups, one or more, in the order they are tried.
 * Backups are stored by config fingerprint (see [AutoSwitchPolicy]); a picked config is identified
 * by its GUID until it is saved.
 */
class AutoSwitchViewModel @JvmOverloads constructor(
    application: Application,
    private val store: AutoSwitchStore = DefaultAutoSwitchStore(application),
) : AndroidViewModel(application) {

    /** A backup entry; [guid] is null when no saved config matches it any more. [group]: its group's name. */
    data class Item(val fingerprint: String, val guid: String?, val name: String, val type: String, val group: String = "")

    /**
     * A saved config that can be added as a backup; [inList] when it already is one. Backups may
     * come from any group; [group] is the name shown with it.
     */
    data class Candidate(
        val guid: String,
        val fingerprint: String,
        val name: String,
        val type: String,
        val inList: Boolean,
        val group: String = "",
    )

    data class UiState(
        val loading: Boolean = true,
        val enabled: Boolean = false,
        val timeoutS: Int = AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
        /** The config selected on the main screen; null when none is selected or it cannot take part. */
        val primary: Item? = null,
        /** Backup entries in order, without the main config; missing ones included. */
        val items: List<Item> = emptyList(),
        /** Configs that can be added (not the main config; no SOCKS/HTTP). */
        val candidates: List<Candidate> = emptyList(),
        /** Saved list entries for the main config (1.0.2 lists could hold it); kept, not shown. */
        val hidden: List<String> = emptyList(),
    ) {
        /** Backups that still match a saved config, in order. */
        val backups: List<Item> get() = items.filter { it.guid != null }

        /** Entries whose config is no longer saved (a seller changed the server). */
        val missing: Int get() = items.count { it.guid == null }

        /** Auto-switch has something to switch between. */
        val ready: Boolean get() = primary != null && backups.isNotEmpty()
    }

    private val _state = MutableStateFlow(UiState())
    val state = _state.asStateFlow()

    /** Reads the options, the selected config and the saved configs. */
    suspend fun refresh() {
        _state.value = withContext(Dispatchers.IO) {
            try {
                build(store.isEnabled(), store.timeoutS(), store.order(), store.selectedGuid(), store.profiles(), store.groups())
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

    /** Appends the offered configs [guids] as backups, in the given order, skipping ones already listed. */
    suspend fun add(guids: List<String>): Boolean {
        val current = _state.value
        val byGuid = current.candidates.associateBy { it.guid }
        val picks = guids.mapNotNull { byGuid[it]?.fingerprint }
        if (picks.isEmpty()) return guids.isEmpty()
        val order = current.items.map { it.fingerprint }.toMutableList()
        picks.forEach { if (it !in order) order += it }
        if (order.size == current.items.size) return true
        return saveOrder(order, "add auto-switch backups")
    }

    /** Moves the backup [fingerprint] one place up ([up]) or down among the shown ones; no-op at either end. */
    suspend fun move(fingerprint: String, up: Boolean): Boolean {
        val order = _state.value.items.map { it.fingerprint }.toMutableList()
        val from = order.indexOf(fingerprint)
        if (from < 0) return false
        val to = if (up) from - 1 else from + 1
        if (to !in order.indices) return true
        order.add(to, order.removeAt(from))
        return saveOrder(order, "reorder auto-switch backups")
    }

    /** Removes the backup [fingerprint]. */
    suspend fun remove(fingerprint: String): Boolean {
        val order = _state.value.items.map { it.fingerprint }
        if (fingerprint !in order) return false
        return saveOrder(order - fingerprint, "remove an auto-switch backup")
    }

    /** Drops every backup whose config is no longer saved. */
    suspend fun removeMissing(): Boolean {
        val items = _state.value.items
        if (items.none { it.guid == null }) return true
        return saveOrder(items.filter { it.guid != null }.map { it.fingerprint }, "remove missing auto-switch backups")
    }

    /**
     * Saves the shown backups [order]. Entries for the current main config are hidden on screen;
     * they are kept at the end, so selecting another main config later finds them again.
     */
    private suspend fun saveOrder(order: List<String>, operation: String): Boolean = save(operation) {
        val full = order + _state.value.hidden.filter { it !in order }
        store.setOrder(full)
        val s = _state.value
        _state.value = build(s.enabled, s.timeoutS, full, store.selectedGuid(), store.profiles(), store.groups())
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
        /**
         * Builds the screen state: the saved list resolved against the saved configs the same way
         * the VPN does it (one config per entry, repeats dropped, the main config left out), and
         * what can be added, grouped by [groups] (ID, name) in tab order.
         */
        fun build(
            enabled: Boolean,
            timeoutS: Int,
            order: List<String>,
            selectedGuid: String?,
            profiles: List<Pair<String, ProfileItem>>,
            groups: List<Pair<String, String>> = emptyList(),
        ): UiState {
            val groupName = groups.toMap()
            val groupRank = groups.mapIndexed { i, (id, _) -> id to i }.toMap()
            fun groupId(p: ProfileItem) = p.subscriptionId?.ifBlank { null } ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
            fun groupOf(p: ProfileItem) = groupName[groupId(p)].orEmpty()
            val withFp = profiles.mapNotNull { (guid, p) -> AutoSwitchPolicy.fingerprint(p)?.let { Triple(guid, p, it) } }
            val primary = withFp.firstOrNull { it.first == selectedGuid }
                ?.let { (guid, p, fp) -> Item(fp, guid, p.remarks, p.configType.name, groupOf(p)) }
            val distinct = order.distinct()
            val hidden = distinct.filter { it == primary?.fingerprint }
            val items = distinct.filter { it != primary?.fingerprint }.map { fp ->
                val match = withFp.firstOrNull { it.third == fp }
                if (match == null) {
                    Item(fp, null, "", "")
                } else {
                    Item(fp, match.first, match.second.remarks, match.second.configType.name, groupOf(match.second))
                }
            }
            val listed = items.map { it.fingerprint }.toSet()
            // Stable sort: by group in tab order (unknown groups last), configs keep their list order.
            val candidates = withFp
                .filter { it.third != primary?.fingerprint }
                .sortedBy { (_, p, _) -> groupRank[groupId(p)] ?: Int.MAX_VALUE }
                .map { (guid, p, fp) -> Candidate(guid, fp, p.remarks, p.configType.name, fp in listed, groupOf(p)) }
            return UiState(
                loading = false,
                enabled = enabled,
                timeoutS = timeoutS.takeIf { it in AutoSwitchPolicy.TIMEOUT_CHOICES_S } ?: AutoSwitchPolicy.DEFAULT_TIMEOUT_S,
                primary = primary,
                items = items,
                candidates = candidates,
                hidden = hidden,
            )
        }
    }
}
