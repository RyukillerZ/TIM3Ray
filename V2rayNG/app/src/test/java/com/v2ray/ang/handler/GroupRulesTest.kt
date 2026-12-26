package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GroupRulesTest {

    @Test
    fun cleanName_trimsJoinsSpacesAndCuts_emptyIsNull() {
        assertEquals("TIM3 VIP", GroupRules.cleanName("  TIM3   VIP  "))
        assertEquals("a".repeat(GroupRules.MAX_NAME_LENGTH), GroupRules.cleanName("a".repeat(50)))
        assertNull(GroupRules.cleanName(""))
        assertNull(GroupRules.cleanName("   \t "))
        // cutting must not leave a trailing space
        assertEquals("x".repeat(31), GroupRules.cleanName("x".repeat(31) + " y"))
    }

    private val groups = listOf(
        GroupRules.Group("", "All", hasUrl = false),
        GroupRules.Group("default", "Default", hasUrl = false),
        GroupRules.Group("vip", "TIM3 VIP", hasUrl = false),
        GroupRules.Group("seller", "Seller sub", hasUrl = true),
    )

    @Test
    fun moveTargets_areOtherPlainGroups_notAllNotSubscriptionsNotTheCurrentOne() {
        assertEquals(listOf("vip"), GroupRules.moveTargets(groups, "default").map { it.id })
        assertEquals(listOf("default"), GroupRules.moveTargets(groups, "vip").map { it.id })
        // from a subscription group both plain groups are offered
        assertEquals(listOf("default", "vip"), GroupRules.moveTargets(groups, "seller").map { it.id })
        assertEquals(emptyList<GroupRules.Group>(), GroupRules.moveTargets(groups.take(2), "default"))
    }

    @Test
    fun moveLists_addsAtTheTop_removesFromEveryOtherList_leavesTheRestOut() {
        val lists = mapOf("a" to listOf("x", "g", "y"), "b" to listOf("z"), "c" to listOf("w"))
        val result = GroupRules.moveLists(lists, "g", "b")
        assertEquals(listOf("g", "z"), result["b"])
        assertEquals(listOf("x", "y"), result["a"])
        assertFalse("c" in result, "an untouched list is not rewritten")
        // the target is written first, so a failure part-way never leaves the config in no group
        assertEquals("b", result.keys.first())
    }

    @Test
    fun moveLists_alsoClearsAConfigListedTwice_andIsEmptyWhenAlreadyThere() {
        val twice = GroupRules.moveLists(mapOf("a" to listOf("g"), "b" to listOf("g", "z"), "t" to emptyList()), "g", "t")
        assertEquals(listOf("g"), twice["t"])
        assertEquals(emptyList<String>(), twice["a"])
        assertEquals(listOf("z"), twice["b"])
        assertEquals(emptyMap<String, List<String>>(), GroupRules.moveLists(mapOf("t" to listOf("g")), "g", "t"))
        // a target with no list yet
        assertEquals(listOf("g"), GroupRules.moveLists(mapOf("a" to listOf("g")), "g", "new")["new"])
    }

    @Test
    fun deleteInfo_countsConfigs_selected_andBackupsInTheGroup() {
        val info = GroupRules.deleteInfo(
            name = "VIP",
            guids = listOf("g1", "g2", "g3"),
            selectedGuid = "g2",
            fingerprints = listOf("f1", null, "f3"),
            backupOrder = listOf("f3", "other", "f1", "f3"),
        )
        assertEquals(GroupRules.DeleteInfo("VIP", configs = 3, holdsSelected = true, backups = 2), info)
        val none = GroupRules.deleteInfo("Empty", emptyList(), "g2", emptyList(), listOf("f1"))
        assertEquals(0, none.configs)
        assertFalse(none.holdsSelected)
        assertEquals(0, none.backups)
        assertTrue(GroupRules.deleteInfo("x", listOf("a"), "a", listOf(null), emptyList()).holdsSelected)
    }
}
