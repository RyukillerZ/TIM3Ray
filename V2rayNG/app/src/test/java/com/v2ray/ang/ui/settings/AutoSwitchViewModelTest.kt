package com.v2ray.ang.ui.settings

import android.app.Application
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
        assertNull(s.backup)
        assertFalse(s.backupMissing)
        assertFalse(s.ready)
    }

    @Test
    fun refresh_mainIsTheSelectedConfig_backupFromTheList_candidatesLeaveOutMainAndHotspot() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(switchedOn = true, timeout = 5, list = listOf(fb), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        val s = model.state.value
        assertFalse(s.loading)
        assertTrue(s.enabled)
        assertEquals(5, s.timeoutS)
        assertEquals("A", s.primary?.name)
        assertEquals("gb", s.backup?.guid)
        assertEquals("B", s.backup?.name)
        assertEquals("SSH", s.backup?.type)
        assertFalse(s.backupMissing)
        assertTrue(s.ready)
        assertEquals(listOf("gb", "gc"), s.candidates.map { it.guid })
    }

    @Test
    fun refresh_a102ListOfSeveral_usesTheFirstSavedConfigThatIsNotTheMainOne() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf(fa, "gone", fc, fb), saved = profiles, selected = "ga"))
        model.refresh()
        assertEquals("gc", model.state.value.backup?.guid)
        assertFalse(model.state.value.backupMissing)
    }

    @Test
    fun refresh_backupGone_isReportedMissing() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf("gone"), saved = profiles, selected = "ga"))
        model.refresh()
        assertNull(model.state.value.backup)
        assertTrue(model.state.value.backupMissing)
        assertFalse(model.state.value.ready)
    }

    @Test
    fun refresh_backupIsTheSelectedConfig_meansNoBackup() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(list = listOf(fb), saved = profiles, selected = "gb"))
        model.refresh()
        assertEquals("B", model.state.value.primary?.name)
        assertNull(model.state.value.backup)
        assertFalse(model.state.value.backupMissing)
        assertFalse(model.state.value.ready)
    }

    @Test
    fun refresh_hotspotOrNothingSelected_hasNoMainConfig() = runBlocking(Dispatchers.IO) {
        for (selected in listOf("gh", null)) {
            val model = vm(FakeStore(list = listOf(fb), saved = profiles, selected = selected))
            model.refresh()
            assertNull(model.state.value.primary)
            assertEquals("gb", model.state.value.backup?.guid)
            assertFalse(model.state.value.ready)
            assertEquals(listOf("ga", "gb", "gc"), model.state.value.candidates.map { it.guid })
        }
    }

    @Test
    fun refresh_emptyList_andReadFailure() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(saved = profiles, selected = "ga"))
        model.refresh()
        assertNull(model.state.value.backup)
        assertFalse(model.state.value.backupMissing)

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
    fun setBackup_replacesTheWholeList_withThatOneConfig() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fa, fb, fc), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.setBackup("gc"))
        assertEquals(listOf(fc), store.list)
        assertEquals("gc", model.state.value.backup?.guid)
        assertEquals(1, store.notified)
    }

    @Test
    fun setBackup_refusesTheMainConfig_hotspotAndUnknown_withoutWriting() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fb), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertFalse(model.setBackup("ga"))
        assertFalse(model.setBackup("gh"))
        assertFalse(model.setBackup("nope"))
        assertEquals(listOf(fb), store.list)
        assertEquals(0, store.notified)
    }

    @Test
    fun clearBackup_emptiesTheList() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fb), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        assertTrue(model.clearBackup())
        assertEquals(emptyList<String>(), store.list)
        assertNull(model.state.value.backup)
        assertFalse(model.state.value.ready)
    }

    @Test
    fun backupWrites_failing_keepTheShownBackup() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fb), saved = profiles, selected = "ga")
        val model = vm(store)
        model.refresh()
        store.failWrites = true
        assertFalse(model.setBackup("gc"))
        assertFalse(model.clearBackup())
        assertEquals("gb", model.state.value.backup?.guid)
        assertEquals(listOf("choose the auto-switch backup", "remove the auto-switch backup"), store.failures)
    }
}
