package com.v2ray.ang.handler

/**
 * TIM3Ray groups: pure rules behind creating, renaming, deleting groups and moving a config to
 * another group. A group is a subscription entry; one without a URL is a plain, user-made group.
 */
object GroupRules {

    /** Longest group name kept; the tab bar has little room. */
    const val MAX_NAME_LENGTH = 32

    /** The name to save: trimmed, inner runs of spaces made one, cut to [MAX_NAME_LENGTH]; null when empty. */
    fun cleanName(raw: String): String? =
        raw.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_LENGTH).trim().ifEmpty { null }

    /** A group as the move and delete rules see it. */
    data class Group(val id: String, val name: String, val hasUrl: Boolean)

    /**
     * Groups a config in [currentGroupId] can be moved to: every other real group without a
     * subscription URL. Not the "All" view (empty id), and not subscription groups, whose next
     * update replaces their configs and would delete the moved one.
     */
    fun moveTargets(groups: List<Group>, currentGroupId: String): List<Group> =
        groups.filter { it.id.isNotEmpty() && !it.hasUrl && it.id != currentGroupId }

    /**
     * The group lists after moving [guid] to [target]: added at the top of the target list (where
     * new configs go) unless already there, and taken out of every other list. Lists that do not
     * change are left out of the result.
     */
    fun moveLists(lists: Map<String, List<String>>, guid: String, target: String): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        val targetList = lists[target].orEmpty()
        if (guid !in targetList) result[target] = listOf(guid) + targetList
        for ((id, list) in lists) {
            if (id != target && guid in list) result[id] = list.filter { it != guid }
        }
        return result
    }

    /** What deleting a group takes with it, for the confirmation. */
    data class DeleteInfo(val name: String, val configs: Int, val holdsSelected: Boolean, val backups: Int)

    /**
     * [guids] are the group's configs and [fingerprints] their auto-switch fingerprints (null for a
     * type auto-switch does not use); [backupOrder] is the saved auto-switch list.
     */
    fun deleteInfo(
        name: String,
        guids: List<String>,
        selectedGuid: String?,
        fingerprints: List<String?>,
        backupOrder: List<String>,
    ): DeleteInfo {
        val inGroup = fingerprints.filterNotNull().toSet()
        return DeleteInfo(
            name = name,
            configs = guids.size,
            holdsSelected = selectedGuid != null && selectedGuid in guids,
            backups = backupOrder.distinct().count { it in inGroup },
        )
    }
}
