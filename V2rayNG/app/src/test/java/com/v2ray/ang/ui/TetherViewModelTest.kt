package com.v2ray.ang.ui

import android.app.Application
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherCenter.Sharing
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class TetherViewModelTest {

    private class FakeGateway(
        override val isSupported: Boolean = true,
        var saved: TetherMode = TetherMode.VPN,
        state: ShizukuState = ShizukuState.READY,
        var embeddedState: Boolean = false,
        var paired: Boolean = false,
        var pairResult: String? = null,
    ) : TetherGateway {
        override val sharing = MutableStateFlow(Sharing())
        override val shizuku = MutableStateFlow(state)
        val calls = mutableListOf<String>()
        var isReadFailing = false
        var isPrepareFailing = false

        override fun savedMode(): TetherMode = if (isReadFailing) error("disk") else saved
        override fun saveMode(mode: TetherMode) { saved = mode }
        override fun prepareFullVpn() { calls += "prepare"; if (isPrepareFailing) error("disk") }
        override fun resolveShizuku() { calls += "shizuku" }
        override fun isEmbedded(): Boolean = embeddedState
        override fun setEmbedded(value: Boolean) { embeddedState = value; calls += "embedded $value" }
        override fun isPaired(): Boolean = paired
        override suspend fun pair(code: String): String? { calls += "pair $code"; if (pairResult == null) paired = true; return pairResult }
        override fun start(mode: TetherMode) { calls += "start $mode" }
        override fun stop() { calls += "stop" }
        override fun traffic(): LongArray { calls += "traffic"; return longArrayOf(7, 9) }
        override fun logFailure(operation: String, error: Exception) { calls += "failed: $operation" }

        fun report(mode: TetherMode, phase: TetherPhase, end: TetherEnd = TetherEnd.NONE, clients: Int = 0) {
            sharing.value = Sharing(mode, TetherStatus(phase, end, clients))
        }
    }

    private fun viewModel(gateway: TetherGateway) =
        TetherViewModel(mock<Application>(), gateway, Dispatchers.Unconfined, CoroutineScope(Dispatchers.Unconfined))

    @Test
    fun startsWithTheSavedMode_andReady() {
        val state = viewModel(FakeGateway(saved = TetherMode.DIRECT)).state.value
        assertEquals(TetherMode.DIRECT, state.mode)
        assertTrue(state.canStart)
        assertFalse(state.canStop)
        assertNull(state.runningMode)
    }

    @Test
    fun unreadableSetting_keepsFullVpn() {
        val gateway = FakeGateway(saved = TetherMode.DIRECT).apply { isReadFailing = true }
        assertEquals(TetherMode.VPN, viewModel(gateway).state.value.mode)
        assertEquals(listOf("failed: read the hotspot mode"), gateway.calls)
    }

    @Test
    fun cannotStart_untilShizukuIsReady() {
        val gateway = FakeGateway(state = ShizukuState.NOT_INSTALLED)
        val vm = viewModel(gateway)
        for (state in listOf(ShizukuState.NOT_INSTALLED, ShizukuState.NOT_RUNNING, ShizukuState.NOT_ALLOWED)) {
            gateway.shizuku.value = state
            assertEquals(state, vm.state.value.shizuku)
            vm.start()
        }
        assertEquals(emptyList<String>(), gateway.calls)
        gateway.shizuku.value = ShizukuState.READY
        vm.start()
        assertEquals(listOf("prepare", "start VPN"), gateway.calls)
    }

    @Test
    fun oldAndroid_offersNothingAndNeverAsksShizuku() {
        val gateway = FakeGateway(isSupported = false)
        val vm = viewModel(gateway)
        vm.start()
        vm.chooseMode(TetherMode.DIRECT)
        assertFalse(vm.state.value.isSupported)
        assertNull(vm.state.value.shizuku)
        assertEquals(TetherMode.VPN, vm.state.value.mode)
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun direct_leavesTheVpnAlone() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        vm.chooseMode(TetherMode.DIRECT)
        assertEquals(TetherMode.DIRECT, gateway.saved)
        vm.start()
        assertEquals(listOf("start DIRECT"), gateway.calls)
    }

    @Test
    fun startsAnyway_whenTheVpnCouldNotBePrepared() {
        val gateway = FakeGateway().apply { isPrepareFailing = true }
        viewModel(gateway).start()
        assertEquals(listOf("prepare", "failed: prepare the VPN for the hotspot", "start VPN"), gateway.calls)
    }

    @Test
    fun whileSharing_theModeIsFixed_andStopIsOffered() {
        val gateway = FakeGateway(saved = TetherMode.VPN)
        val vm = viewModel(gateway)
        gateway.report(TetherMode.DIRECT, TetherPhase.ON, clients = 2)
        val state = vm.state.value
        assertEquals(TetherMode.DIRECT, state.mode)
        assertEquals(TetherMode.DIRECT, state.runningMode)
        assertEquals(2, state.status.clients)
        assertFalse(state.canStart)
        vm.start()
        vm.chooseMode(TetherMode.VPN)
        assertEquals(TetherMode.DIRECT, vm.state.value.mode)
        vm.stop()
        assertEquals(listOf("stop"), gateway.calls)
    }

    @Test
    fun startingAndWaiting_canBeStopped_stoppingCannot() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        for (phase in listOf(TetherPhase.STARTING, TetherPhase.WAITING)) {
            gateway.report(TetherMode.VPN, phase)
            assertTrue(vm.state.value.canStop, phase.name)
        }
        gateway.report(TetherMode.VPN, TetherPhase.STOPPING)
        assertFalse(vm.state.value.canStop)
        vm.stop()
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun ending_showsWhy_clearsTheNumbers_andAllowsAnotherStart() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        gateway.report(TetherMode.VPN, TetherPhase.ON)
        runBlocking { withTimeoutOrNull(300) { vm.followTraffic() } }
        assertEquals(7L to 9L, vm.state.value.bytesUp to vm.state.value.bytesDown)
        gateway.report(TetherMode.VPN, TetherPhase.OFF, TetherEnd.IDLE)
        val state = vm.state.value
        assertEquals(TetherEnd.IDLE, state.status.end)
        assertEquals(0L to 0L, state.bytesUp to state.bytesDown)
        assertNull(state.runningMode)
        assertTrue(state.canStart)
    }

    @Test
    fun embeddedWithoutPairing_cannotStart_shizukuStateIrrelevant() {
        val gateway = FakeGateway(embeddedState = true, paired = false, state = ShizukuState.NOT_INSTALLED)
        val vm = viewModel(gateway)
        assertTrue(vm.state.value.isEmbedded)
        assertFalse(vm.state.value.canStart)
        vm.start()
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun embeddedPaired_canStart_withoutShizuku() {
        val gateway = FakeGateway(embeddedState = true, paired = true, state = ShizukuState.NOT_INSTALLED, saved = TetherMode.DIRECT)
        val vm = viewModel(gateway)
        assertTrue(vm.state.value.canStart)
        vm.start()
        assertEquals(listOf("start DIRECT"), gateway.calls)
    }

    @Test
    fun pairing_marksPaired_onSuccess_andReportsError_onFailure() {
        val ok = FakeGateway(embeddedState = true)
        val vmOk = viewModel(ok)
        vmOk.pair("123456")
        assertTrue(vmOk.state.value.isPaired)
        assertFalse(vmOk.state.value.isPairing)
        assertNull(vmOk.state.value.pairError)
        assertEquals(listOf("pair 123456"), ok.calls)

        val bad = FakeGateway(embeddedState = true, pairResult = "wrong code")
        val vmBad = viewModel(bad)
        vmBad.pair("000000")
        assertFalse(vmBad.state.value.isPaired)
        assertEquals("wrong code", vmBad.state.value.pairError)
    }

    @Test
    fun pairing_ignoresBadCodeLength() {
        val gateway = FakeGateway(embeddedState = true)
        val vm = viewModel(gateway)
        vm.pair("12")
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun choosingTransport_persists_andGatesStart() {
        val gateway = FakeGateway(embeddedState = false, state = ShizukuState.READY)
        val vm = viewModel(gateway)
        // shizuku ready -> can start on the shizuku transport
        assertTrue(vm.state.value.canStart)
        vm.chooseTransport(true)
        assertTrue(vm.state.value.isEmbedded)
        assertTrue(gateway.calls.contains("embedded true"))
        // embedded but not paired -> cannot start
        assertFalse(vm.state.value.canStart)
    }

    @Test
    fun trafficIsNotRead_unlessSharing() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        runBlocking { withTimeoutOrNull(300) { vm.followTraffic() } }
        gateway.report(TetherMode.VPN, TetherPhase.WAITING)
        runBlocking { withTimeoutOrNull(300) { vm.followTraffic() } }
        assertEquals(emptyList<String>(), gateway.calls)
    }
}
