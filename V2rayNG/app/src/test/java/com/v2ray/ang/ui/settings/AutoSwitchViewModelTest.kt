package com.v2ray.ang.ui.settings

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class AutoSwitchViewModelTest {

    private class FakeStore(
        var switchedOn: Boolean = false,
        var timeout: Int = 8,
        var list: List<String> = emptyList(),
        var saved: List<Pair<String, ProfileItem>> = emptyList(),
        var selected: String? = null,
        var groupList: List<Pair<String, String>> = emptyList(),
        var failWrites: Boolean = false,
        var failReads: Boolean = false,
    ) : AutoSwitchStore {
        var notified = 0
        val failures = ArrayList<String>()

        private fun write() {
            if (failWrites) throw IllegalStateException("disk full")
        }

        override fun isEnabled(): Boolean {
            if (failReads) throw IllegalStateException("broken")
            return switchedOn
        }

        override fun setEnabled(enabled: Boolean) {
            write()
            switchedOn = enabled
        }

        override fun timeoutS() = timeout
        override fun setTimeoutS(seconds: Int) {
            write()
            timeout = seconds
        }

        override fun order() = list
        override fun setOrder(fingerprints: List<String>) {
            write()
            list = fingerprints
        }

        override fun profiles() = saved
        override fun selectedGuid() = selected
        override fun groups() = groupList
        override fun notifyDaemon() {
            notified++
        }

        override fun logFailure(operation: String, error: Exception) {
            failures += operation
        }
    }

    private fun vless(name: String, server: String) = ProfileItem.create(EConfigType.VLESS).apply {
        remarks = name
        this.server = server
        serverPort = "443"
    }

    private val a = vless("A", "a.example")
    private val b = ProfileItem.create(EConfigType.SSH).apply { remarks = "B"; server = "b.example"; serverPort = "22" }
    private val c = vless("C", "c.example")
    private val hotspot = ProfileItem.create(EConfigType.SOCKS).apply { remarks = "Hotspot"; server = "192.168.43.1"; serverPort = "10808" }
    private val fa = AutoSwitchPolicy.fingerprint(a)!!
    private val fb = AutoSwitchPolicy.fingerprint(b)!!
    private val fc = AutoSwitchPolicy.fingerprint(c)!!
    private val profiles = listOf("ga" to a, "gb" to b, "gc" to c, "gh" to hotspot)

    private fun vm(store: FakeStore) = AutoSwitchViewModel(mock<Application>(), store)

    @Test
    fun initialState_isLoadingWithDefaults() {
        val s = vm(FakeStore()).state.value
        assertTrue(s.loading)
        assertFalse(s.enabled)
        assertEquals(AutoSwitchPolicy.DEFAULT_TIMEOUT_S, s.timeoutS)
        assertNull(s.primary)
        assertEquals(emptyList<AutoSwitchViewModel.Item>(), s.items)
        assertEquals(0, s.missing)
        assertFalse(s.ready)
    }

    @Test
    fun refresh_mainIsTheSelectedConfig_backupsInOrder_candidatesLeaveOutMainAndHotspot() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(switchedOn = true, timeout = 5, list = listOf(fc, fb), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        val s = model.state.value
        assertFalse(s.loading)
        assertTrue(s.enabled)
        assertEquals(5, s.timeoutS)
        assertEquals("A", s.primary?.name)
        assertEquals(listOf("C", "B"), s.backups.map { it.name })
        assertEquals(listOf("VLESS", "SSH"), s.backups.map { it.type })
        assertEquals(0, s.missing)
        assertTrue(s.ready)
        assertEquals(listOf("gb" to true, "gc" to true), s.candidates.map { it.guid to it.inList })
    }

    @Test
    fun refresh_oneBackupIsEnough() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf(fb), saved = profiles, selected = "ga"))
        model.refresh()
        assertEquals(listOf("gb"), model.state.value.backups.map { it.guid })
        assertTrue(model.state.value.ready)
        assertEquals(listOf("gb" to true, "gc" to false), model.state.value.candidates.map { it.guid to it.inList })
    }

    @Test
    fun refresh_a102ListHoldingTheMainConfig_hidesIt_andDropsRepeats() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf(fa, fc, fb, fc), saved = profiles, selected = "ga"))
        model.refresh()
        assertEquals(listOf("gc", "gb"), model.state.value.backups.map { it.guid })
        assertEquals(listOf(fa), model.state.value.hidden)
    }

    @Test
    fun refresh_goneBackups_areCountedMissing_andTheRestStillWork() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf("gone1", fb, "gone2"), saved = profiles, selected = "ga"))
        model.refresh()
        assertEquals(2, model.state.value.missing)
        assertEquals(listOf("gb"), model.state.value.backups.map { it.guid })
        assertTrue(model.state.value.ready)

        val onlyGone = vm(FakeStore(list = listOf("gone"), saved = profiles, selected = "ga"))
        onlyGone.refresh()
        assertEquals(1, onlyGone.state.value.missing)
        assertFalse(onlyGone.state.value.ready)
    }

    @Test
    fun refresh_hotspotOrNothingSelected_hasNoMainConfig() = runBlocking(Dispatchers.IO) {
        for (selected in listOf("gh", null)) {
            val model = vm(FakeStore(list = listOf(fb), saved = profiles, selected = selected))
            model.refresh()
            assertNull(model.state.value.primary)
            assertEquals(listOf("gb"), model.state.value.backups.map { it.guid })
            assertFalse(model.state.value.ready)
            assertEquals(listOf("ga", "gb", "gc"), model.state.value.candidates.map { it.guid })
        }
    }

    @Test
    fun refresh_emptyList_andReadFailure() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(saved = profiles, selected = "ga"))
        model.refresh()
        assertEquals(emptyList<AutoSwitchViewModel.Item>(), model.state.value.items)
        assertFalse(model.state.value.ready)

        val broken = FakeStore(failReads = true)
        val failed = vm(broken)
        failed.refresh()
        assertFalse(failed.state.value.loading)
        assertNull(failed.state.value.primary)
        assertEquals(listOf("read the auto-switch options"), broken.failures)
    }

    @Test
    fun refresh_unknownStoredTimeout_fallsBackToDefault() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(timeout = 42))
        model.refresh()
        assertEquals(AutoSwitchPolicy.DEFAULT_TIMEOUT_S, model.state.value.timeoutS)
    }

    @Test
    fun setEnabled_savesAndNotifies_orReportsFailure() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(saved = profiles)
        val model = vm(store)
        model.refresh()
        assertTrue(model.setEnabled(true))
        assertTrue(store.switchedOn)
        assertTrue(model.state.value.enabled)
        assertEquals(1, store.notified)

        store.failWrites = true
        assertFalse(model.setEnabled(false))
        assertTrue(model.state.value.enabled) // unchanged on failure
        assertEquals(1, store.notified)
        assertEquals(listOf("save the auto-switch switch"), store.failures)
    }

    @Test
    fun setTimeout_acceptsOnlyTheChoices() = runBlocking(Dispatchers.IO) {
        val store = FakeStore()
        val model = vm(store)
        assertTrue(model.setTimeout(10))
        assertEquals(10, store.timeout)
        assertEquals(10, model.state.value.timeoutS)
        assertFalse(model.setTimeout(7))
        assertEquals(10, store.timeout)
    }

    @Test
    fun add_appendsInTapOrder_skipsListedMainHotspotAndUnknown() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.add(listOf("gc", "gb")))
        assertEquals(listOf(fc, fb), store.list)
        assertEquals(listOf("C", "B"), model.state.value.backups.map { it.name })
        assertEquals(1, store.notified)
        // already listed: nothing to save
        assertTrue(model.add(listOf("gb")))
        assertEquals(1, store.notified)
        // the main config, a hotspot config and an unknown GUID are not offered
        assertFalse(model.add(listOf("ga", "gh", "nope")))
        assertEquals(listOf(fc, fb), store.list)
        assertEquals(1, store.notified)
    }

    @Test
    fun move_reordersWithinTheBackups_endsAreNoOps() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fb, fc), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.move(fc, up = true))
        assertEquals(listOf(fc, fb), store.list)
        assertTrue(model.move(fc, up = false))
        assertEquals(listOf(fb, fc), store.list)
        val writes = store.notified
        assertTrue(model.move(fb, up = true))   // already first
        assertTrue(model.move(fc, up = false))  // already last
        assertEquals(writes, store.notified)
        assertFalse(model.move("nope", up = true))
    }

    @Test
    fun saving_keepsAHiddenMainConfigEntry_atTheEnd() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fb, fa, fc), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.move(fc, up = true))
        assertEquals(listOf(fc, fb, fa), store.list)
        assertEquals(listOf("C", "B"), model.state.value.backups.map { it.name })
    }

    @Test
    fun remove_andRemoveMissing() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf("gone", fb, fc), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.remove(fb))
        assertEquals(listOf("gone", fc), store.list)
        assertFalse(model.remove("nope"))
        assertTrue(model.removeMissing())
        assertEquals(listOf(fc), store.list)
        assertEquals(0, model.state.value.missing)
        val writes = store.notified
        assertTrue(model.removeMissing()) // nothing missing: no write
        assertEquals(writes, store.notified)
        assertTrue(model.remove(fc))
        assertEquals(emptyList<String>(), store.list)
        assertFalse(model.state.value.ready)
    }

    @Test
    fun listWrites_failing_keepTheShownList() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf("gone", fb, fc), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        store.failWrites = true
        assertTrue(model.add(listOf("gc"))) // already a backup: nothing to write
        assertFalse(model.move(fc, up = true))
        assertFalse(model.remove(fb))
        assertFalse(model.removeMissing())
        assertEquals(listOf("B", "C"), model.state.value.backups.map { it.name })
        assertEquals(1, model.state.value.missing)
        assertEquals(
            listOf("reorder auto-switch backups", "remove an auto-switch backup", "remove missing auto-switch backups"),
            store.failures,
        )
    }

    @Test
    fun groups_namesAreShown_andCandidatesAreSortedByGroupInTabOrder() = runBlocking(Dispatchers.IO) {
        val inGroups = listOf(
            "ga" to profiles.first { it.first == "ga" }.second.copy(subscriptionId = "vip"),
            "gb" to profiles.first { it.first == "gb" }.second.copy(subscriptionId = ""),
            "gc" to profiles.first { it.first == "gc" }.second.copy(subscriptionId = "seller"),
        )
        val store = FakeStore(
            list = listOf(fc), saved = inGroups, selected = "gb",
            groupList = listOf(AppConfig.DEFAULT_SUBSCRIPTION_ID to "Default", "seller" to "Seller", "vip" to "VIP"),
        )
        val model = vm(store)
        model.refresh()
        val s = model.state.value
        assertEquals("Default", s.primary?.group) // an empty group ID is the default group
        assertEquals(listOf("C" to "Seller"), s.backups.map { it.name to it.group })
        // tab order: Seller before VIP, whatever the list order of the configs
        assertEquals(listOf("gc" to "Seller", "ga" to "VIP"), s.candidates.map { it.guid to it.group })
    }

    @Test
    fun groups_unknownGroup_hasNoName_andComesLast() = runBlocking(Dispatchers.IO) {
        val inGroups = listOf(
            "ga" to profiles.first { it.first == "ga" }.second.copy(subscriptionId = "gone"),
            "gb" to profiles.first { it.first == "gb" }.second.copy(subscriptionId = "vip"),
        )
        val model = vm(FakeStore(saved = inGroups, groupList = listOf("vip" to "VIP")))
        model.refresh()
        assertEquals(listOf("gb" to "VIP", "ga" to ""), model.state.value.candidates.map { it.guid to it.group })
    }
}
