package com.v2ray.ang.ui.settings

import android.app.Application
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class AutoSwitchViewModelTest {

    private class FakeStore(
        var switchedOn: Boolean = false,
        var timeout: Int = 8,
        var list: List<String> = emptyList(),
        var saved: List<Pair<String, ProfileItem>> = emptyList(),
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
        assertTrue(s.items.isEmpty())
        assertFalse(s.enoughConfigs)
    }

    @Test
    fun refresh_resolvesTheList_countsMissing_andOffersOnlyEligibleConfigs() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(switchedOn = true, timeout = 5, list = listOf(fb, "gone", fa), saved = profiles)
        val model = vm(store)
        model.refresh()
        val s = model.state.value
        assertFalse(s.loading)
        assertTrue(s.enabled)
        assertEquals(5, s.timeoutS)
        assertEquals(listOf("gb", null, "ga"), s.items.map { it.guid })
        assertEquals(listOf("B", "", "A"), s.items.map { it.name })
        assertEquals(1, s.missing)
        assertTrue(s.enoughConfigs)
        // The hotspot SOCKS config is never offered; listed ones are marked.
        assertEquals(listOf("ga" to true, "gb" to true, "gc" to false), s.candidates.map { it.guid to it.inList })
    }

    @Test
    fun refresh_emptyList_andReadFailure() = runBlocking(Dispatchers.IO) {
        val model = vm(FakeStore(saved = profiles))
        model.refresh()
        assertTrue(model.state.value.items.isEmpty())
        assertFalse(model.state.value.enoughConfigs)

        val broken = FakeStore(failReads = true)
        val failed = vm(broken)
        failed.refresh()
        assertFalse(failed.state.value.loading)
        assertTrue(failed.state.value.items.isEmpty())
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
    fun add_appendsInTapOrder_skipsListedAndUnknown() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fa), saved = profiles)
        val model = vm(store)
        model.refresh()
        assertTrue(model.add(listOf("gc", "ga", "nope", "gb")))
        assertEquals(listOf(fa, fc, fb), store.list)
        assertEquals(listOf("ga", "gc", "gb"), model.state.value.items.map { it.guid })
        val notified = store.notified
        assertTrue(model.add(listOf("ga"))) // nothing new: no write
        assertEquals(notified, store.notified)
        assertTrue(model.add(emptyList()))
    }

    @Test
    fun move_byFingerprint_andStopsAtTheEnds() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fa, fb, fc), saved = profiles)
        val model = vm(store)
        model.refresh()
        assertTrue(model.move(fc, up = true))
        assertEquals(listOf(fa, fc, fb), store.list)
        assertTrue(model.move(fa, up = false))
        assertEquals(listOf(fc, fa, fb), store.list)
        assertTrue(model.move(fc, up = true)) // already first
        assertEquals(listOf(fc, fa, fb), store.list)
        assertTrue(model.move(fb, up = false)) // already last
        assertEquals(listOf(fc, fa, fb), store.list)
        assertFalse(model.move("unknown", up = true))
    }

    @Test
    fun remove_andRemoveMissing() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fa, "gone", fb), saved = profiles)
        val model = vm(store)
        model.refresh()
        assertTrue(model.remove(fa))
        assertEquals(listOf("gone", fb), store.list)
        assertFalse(model.remove("never-listed"))
        assertTrue(model.removeMissing())
        assertEquals(listOf(fb), store.list)
        assertEquals(0, model.state.value.missing)
        val notified = store.notified
        assertTrue(model.removeMissing()) // nothing missing: no write
        assertEquals(notified, store.notified)
    }

    @Test
    fun listWrites_failing_keepTheShownList() = runBlocking(Dispatchers.IO) {
        val store = FakeStore(list = listOf(fa, fb), saved = profiles)
        val model = vm(store)
        model.refresh()
        store.failWrites = true
        assertFalse(model.move(fb, up = true))
        assertEquals(listOf("ga", "gb"), model.state.value.items.map { it.guid })
        assertEquals(listOf("reorder auto-switch"), store.failures)
    }
}
