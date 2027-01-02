package com.v2ray.ang.ui

import android.app.Application
import com.v2ray.ang.hotspot.HotspotSupport
import com.v2ray.ang.hotspot.PairingState
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherCenter.Sharing
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherStatus
import com.v2ray.ang.ui.TetherViewModel.SetupStep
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
        override val support: HotspotSupport? = HotspotSupport.READY,
        private val read: HotspotSupport = HotspotSupport.READY,
        var saved: TetherMode = TetherMode.VPN,
        state: ShizukuState = ShizukuState.READY,
        var embeddedState: Boolean = false,
        var paired: Boolean = false,
        var isNotifying: Boolean = true,
        var developerOff: Boolean = false,
    ) : TetherGateway {
        override val sharing = MutableStateFlow(Sharing())
        override val shizuku = MutableStateFlow(state)
        val calls = mutableListOf<String>()
        var isReadFailing = false
        var isPrepareFailing = false

        override fun readSupport(): HotspotSupport { calls += "read support"; return if (isReadFailing) error("disk") else read }
        override fun savedMode(): TetherMode = if (isReadFailing) error("disk") else saved
        override fun saveMode(mode: TetherMode) { saved = mode }
        override fun prepareFullVpn() { calls += "prepare"; if (isPrepareFailing) error("disk") }
        override fun resolveShizuku() { calls += "shizuku" }
        override fun isEmbedded(): Boolean = embeddedState
        override fun setEmbedded(value: Boolean) { embeddedState = value; calls += "embedded $value" }
        override fun isPaired(): Boolean = paired
        override val pairing = MutableStateFlow(PairingState.OFF)
        override fun startPairing() { calls += "setup" }
        override fun enterCode(code: String) { calls += "code $code" }
        override fun canNotify(): Boolean = isNotifying
        override fun isDeveloperOff(): Boolean = developerOff
        var isSearchAllowed = true
        var isRefused = false
        var isKept = false
        override fun canSearch(): Boolean = isSearchAllowed
        override fun isDebuggingRefused(): Boolean = isRefused
        override fun isDebuggingKept(): Boolean = isKept
        override fun keepDebugging(isKept: Boolean) { this.isKept = isKept; calls += "keep $isKept" }
        var isDeveloperUnwanted: Boolean? = false
        var canShowDeveloper = false
        override fun isDeveloperOffWanted(): Boolean? = isDeveloperUnwanted
        override fun wantDeveloperOff(isWanted: Boolean) { isDeveloperUnwanted = isWanted; calls += "developer off $isWanted" }
        override fun showDeveloperOptions(): Boolean { if (canShowDeveloper) calls += "show developer"; return canShowDeveloper }
        var isStaying = false
        override fun isKeptOn(): Boolean = isStaying
        override fun keepOn(isWanted: Boolean) { isStaying = isWanted; calls += "stay $isWanted" }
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
        val gateway = FakeGateway(support = HotspotSupport.TOO_OLD)
        val vm = viewModel(gateway)
        vm.start()
        vm.chooseMode(TetherMode.DIRECT)
        assertFalse(vm.state.value.isSupported)
        assertNull(vm.state.value.shizuku)
        assertEquals(TetherMode.VPN, vm.state.value.mode)
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun android11And12_followTheirHotspotModule() {
        val old = FakeGateway(support = null, read = HotspotSupport.NEEDS_SYSTEM_UPDATE)
        val waiting = viewModel(old)
        waiting.start()
        assertEquals(HotspotSupport.NEEDS_SYSTEM_UPDATE, waiting.state.value.support)
        assertFalse(waiting.state.value.needsSetup)
        assertNull(waiting.state.value.shizuku)
        assertEquals(listOf("read support"), old.calls)

        val updated = viewModel(FakeGateway(support = null, embeddedState = true))
        assertTrue(updated.state.value.isSupported)
        assertTrue(updated.state.value.needsSetup)
    }

    @Test
    fun unreadableModule_isLeftToTheStart() {
        val gateway = FakeGateway(support = null, read = HotspotSupport.NEEDS_SYSTEM_UPDATE).apply { isReadFailing = true }
        assertTrue(viewModel(gateway).state.value.isSupported)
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
    fun setup_followsThePairing_andIsDoneOnce() {
        val gateway = FakeGateway(embeddedState = true)
        val vm = viewModel(gateway)
        assertTrue(vm.state.value.needsSetup)
        vm.startSetup()
        gateway.pairing.value = PairingState.CODE_WANTED
        assertTrue(vm.state.value.isPairing)
        assertFalse(vm.state.value.canChooseTransport)
        gateway.pairing.value = PairingState.WRONG_CODE
        assertTrue(vm.state.value.isPairing)
        assertFalse(vm.state.value.canStart)
        gateway.paired = true
        gateway.pairing.value = PairingState.DONE
        assertFalse(vm.state.value.isPairing)
        assertFalse(vm.state.value.needsSetup)
        assertTrue(vm.state.value.canStart)
        assertEquals(listOf("setup"), gateway.calls)
    }

    @Test
    fun developerOptionsOff_comeFirst_andTheSetupWaits() {
        val gateway = FakeGateway(embeddedState = true, developerOff = true)
        val vm = viewModel(gateway)
        assertEquals(SetupStep.DEVELOPER_OPTIONS, vm.startSetup())
        assertTrue(vm.state.value.isDeveloperOff)
        assertEquals(emptyList<String>(), gateway.calls)
        gateway.developerOff = false
        assertEquals(SetupStep.WIRELESS_DEBUGGING, vm.startSetup())
        assertFalse(vm.state.value.isDeveloperOff)
        assertEquals(listOf("setup"), gateway.calls)
    }

    @Test
    fun developerOptionsThatStillLookOff_neverBlockTheSetupTwice() {
        val gateway = FakeGateway(embeddedState = true, developerOff = true)
        val vm = viewModel(gateway)
        vm.startSetup()
        assertEquals(SetupStep.WIRELESS_DEBUGGING, vm.startSetup())
        assertEquals(listOf("setup"), gateway.calls)
    }

    @Test
    fun withoutTheNetworkPermission_theSetupAsksForIt_insteadOfSearchingInVain() {
        val gateway = FakeGateway(embeddedState = true).apply { isSearchAllowed = false }
        val vm = viewModel(gateway)
        assertEquals(SetupStep.PERMISSION, vm.startSetup())
        assertTrue(vm.state.value.isSearchBlocked)
        assertEquals(emptyList<String>(), gateway.calls)
        gateway.isSearchAllowed = true
        assertEquals(SetupStep.WIRELESS_DEBUGGING, vm.startSetup())
        assertFalse(vm.state.value.isSearchBlocked)
    }

    @Test
    fun debuggingTheUserHasToTurnOn_startsTheHotspotOnReturn_once() {
        val gateway = FakeGateway(embeddedState = true, paired = true, saved = TetherMode.DIRECT)
        val vm = viewModel(gateway)
        vm.onReturned()
        gateway.report(TetherMode.DIRECT, TetherPhase.OFF, TetherEnd.NEEDS_DEBUGGING)
        assertTrue(vm.state.value.needsDebugging)
        vm.onReturned()
        assertEquals(emptyList<String>(), gateway.calls)
        vm.onSettingsOpened()
        vm.onReturned()
        vm.onReturned()
        assertEquals(listOf("start DIRECT"), gateway.calls)
    }

    @Test
    fun settingsOpenedForAnotherReason_startNothing() {
        val gateway = FakeGateway(embeddedState = true, paired = true)
        val vm = viewModel(gateway)
        vm.onSettingsOpened()
        vm.onReturned()
        assertEquals(emptyList<String>(), gateway.calls)
    }

    @Test
    fun keepingDebugging_isOnlyOffered_whereAndroidRefuses() {
        val gateway = FakeGateway(embeddedState = true, paired = true)
        val vm = viewModel(gateway)
        assertFalse(vm.state.value.canKeepDebugging)
        vm.keepDebugging(true)
        assertEquals(emptyList<String>(), gateway.calls)
        gateway.isRefused = true
        gateway.report(TetherMode.VPN, TetherPhase.OFF, TetherEnd.NEEDS_DEBUGGING)
        assertTrue(vm.state.value.canKeepDebugging)
        vm.keepDebugging(true)
        assertTrue(vm.state.value.isDebuggingKept)
        assertEquals(listOf("keep true"), gateway.calls)
    }

    @Test
    fun turningDeveloperOptionsOff_isOfferedOnceSetUp_andSaved() {
        val gateway = FakeGateway(embeddedState = true)
        val vm = viewModel(gateway)
        assertFalse(vm.state.value.canTurnDeveloperOff)
        vm.turnDeveloperOff(false)
        assertEquals(emptyList<String>(), gateway.calls)

        gateway.paired = true
        gateway.pairing.value = PairingState.DONE
        assertTrue(vm.state.value.canTurnDeveloperOff)
        assertEquals(false, vm.state.value.isDeveloperOffWanted)
        vm.turnDeveloperOff(true)
        assertEquals(true, vm.state.value.isDeveloperOffWanted)
        assertEquals(listOf("developer off true"), gateway.calls)
        assertEquals(true, viewModel(gateway).state.value.isDeveloperOffWanted)

        gateway.isDeveloperUnwanted = null
        assertFalse(viewModel(gateway).state.value.canTurnDeveloperOff)
    }

    @Test
    fun withoutDevices_goesOffUnlessChosen_andTheChoiceStays() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        assertFalse(vm.state.value.isKeptOn)
        gateway.report(TetherMode.VPN, TetherPhase.ON) // also while sharing
        vm.keepOn(true)
        assertTrue(vm.state.value.isKeptOn)
        assertTrue(viewModel(gateway).state.value.isKeptOn)
        vm.keepOn(false)
        assertFalse(viewModel(gateway).state.value.isKeptOn)
        assertEquals(listOf("stay true", "stay false"), gateway.calls)
    }

    @Test
    fun phoneTimerInTheWay_isShownUntilTheNextStart() {
        val gateway = FakeGateway()
        val vm = viewModel(gateway)
        gateway.report(TetherMode.VPN, TetherPhase.OFF, TetherEnd.PHONE_TIMER)
        assertTrue(vm.state.value.isPhoneTimerInTheWay)
        assertTrue(vm.state.value.canStart)
        gateway.report(TetherMode.VPN, TetherPhase.STARTING)
        assertFalse(vm.state.value.isPhoneTimerInTheWay)
    }

    @Test
    fun turningDeveloperOptionsOff_isNotOffered_whileDebuggingIsKept() {
        val gateway = FakeGateway(embeddedState = true, paired = true).apply { isRefused = true }
        val vm = viewModel(gateway)
        assertTrue(vm.state.value.canTurnDeveloperOff)
        vm.keepDebugging(true)
        assertFalse(vm.state.value.canTurnDeveloperOff)
    }

    @Test
    fun developerOptionsAreShown_beforeTheUserIsSentThere() {
        val gateway = FakeGateway(embeddedState = true, paired = true, saved = TetherMode.DIRECT).apply { canShowDeveloper = true }
        val vm = viewModel(gateway)
        gateway.report(TetherMode.DIRECT, TetherPhase.OFF, TetherEnd.NEEDS_DEBUGGING)
        vm.onSettingsOpened()
        vm.onReturned()
        assertEquals(listOf("show developer", "start DIRECT"), gateway.calls)
    }

    @Test
    fun setUpAgain_turnsDeveloperOptionsOnItself() {
        val gateway = FakeGateway(embeddedState = true, developerOff = true).apply { canShowDeveloper = true }
        val vm = viewModel(gateway)
        assertEquals(SetupStep.WIRELESS_DEBUGGING, vm.startSetup())
        assertFalse(vm.state.value.isDeveloperOff)
    }

    @Test
    fun setupThatLeavesDebuggingOn_isDoneToo() {
        val gateway = FakeGateway(embeddedState = true).apply { isRefused = true }
        val vm = viewModel(gateway)
        gateway.paired = true
        gateway.pairing.value = PairingState.DONE_LEFT_ON
        assertFalse(vm.state.value.isPairing)
        assertTrue(vm.state.value.canStart)
        assertTrue(vm.state.value.canKeepDebugging)
    }

    @Test
    fun code_isPassedOn_onlyWhileSettingUp_andOnlyWhenComplete() {
        val gateway = FakeGateway(embeddedState = true, isNotifying = false)
        val vm = viewModel(gateway)
        vm.enterCode("123456")
        vm.startSetup()
        assertFalse(vm.state.value.canNotify)
        gateway.pairing.value = PairingState.SEARCHING
        vm.enterCode("")
        vm.enterCode("12")
        vm.enterCode("123456")
        assertEquals(listOf("setup", "code 123456"), gateway.calls)
    }

    @Test
    fun forgottenPairing_offersTheSetupAgain() {
        val gateway = FakeGateway(embeddedState = true, paired = true)
        val vm = viewModel(gateway)
        assertTrue(vm.state.value.canStart)
        gateway.paired = false
        gateway.report(TetherMode.VPN, TetherPhase.OFF, TetherEnd.NEEDS_PAIRING)
        assertTrue(vm.state.value.needsSetup)
        assertFalse(vm.state.value.canStart)
    }

    @Test
    fun afterARestartOfThePhone_wirelessDebuggingIsAskedFor_andStartStaysPossible() {
        val gateway = FakeGateway(embeddedState = true, paired = true)
        val vm = viewModel(gateway)
        gateway.report(TetherMode.VPN, TetherPhase.OFF, TetherEnd.NEEDS_WIRELESS)
        assertTrue(vm.state.value.needsWireless)
        assertTrue(vm.state.value.canStart)
        assertFalse(vm.state.value.needsSetup)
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
