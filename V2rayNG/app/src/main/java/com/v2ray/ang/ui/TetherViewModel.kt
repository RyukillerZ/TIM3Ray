package com.v2ray.ang.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.R
import com.v2ray.ang.hotspot.PAIRING_CODE_LENGTH
import com.v2ray.ang.hotspot.PairingState
import com.v2ray.ang.hotspot.ShizukuState
import com.v2ray.ang.hotspot.TetherEnd
import com.v2ray.ang.hotspot.TetherMode
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.hotspot.TetherStatus
import com.v2ray.ang.ui.base.BaseViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** State and actions of the "Hotspot without setup" screen. */
class TetherViewModel @JvmOverloads constructor(
    application: Application,
    private val gateway: TetherGateway = DefaultTetherGateway(application),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Null for the ViewModel's own scope; the JVM tests have no main thread. */
    testScope: CoroutineScope? = null,
) : BaseViewModel(application) {

    data class UiState(
        val isSupported: Boolean = true,
        /** Null until Shizuku's state is known, so that the screen does not flash a wrong hint. */
        val shizuku: ShizukuState? = null,
        val mode: TetherMode = TetherMode.VPN,
        /** The mode of the session that is running, or null. */
        val runningMode: TetherMode? = null,
        val status: TetherStatus = TetherStatus(),
        val bytesUp: Long = 0,
        val bytesDown: Long = 0,
        /** true = built-in starter (no Shizuku app); false = external Shizuku. */
        val isEmbedded: Boolean = true,
        /** Built-in starter: paired once over wireless debugging. Null until known, as above. */
        val isPaired: Boolean? = null,
        val pairing: PairingState = PairingState.OFF,
        val canNotify: Boolean = true,
        /** Android hides Wireless debugging until its Developer options are turned on. */
        val isDeveloperOff: Boolean = false,
    ) {
        /** The chosen transport is ready to bring the helper up. */
        val transportReady: Boolean get() = if (isEmbedded) isPaired == true else shizuku == ShizukuState.READY
        val canStart: Boolean get() = isSupported && transportReady && !status.phase.isRunning
        val canStop: Boolean get() = status.phase.isRunning && status.phase != TetherPhase.STOPPING

        /** While sharing, the choice changes by stopping first: a switch would drop every device anyway. */
        val canChooseMode: Boolean get() = isSupported && !status.phase.isRunning
        val canChooseTransport: Boolean get() = isSupported && !status.phase.isRunning && !isPairing

        val isPairing: Boolean
            get() = pairing == PairingState.SEARCHING || pairing == PairingState.CODE_WANTED ||
                pairing == PairingState.WORKING || pairing == PairingState.WRONG_CODE

        /** The one-time setup of the built-in starter is what comes next. */
        val needsSetup: Boolean get() = isSupported && isEmbedded && isPaired == false && !status.phase.isRunning

        /** After a restart of the phone: Wireless debugging once more. */
        val needsWireless: Boolean get() = !needsSetup && status.end == TetherEnd.NEEDS_WIRELESS
    }

    private val scope = testScope ?: viewModelScope
    private val _state = MutableStateFlow(UiState(isSupported = gateway.isSupported))
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        scope.launch {
            val saved = withContext(ioDispatcher) { attempt("read the hotspot mode") { gateway.savedMode() } }
            if (saved != null) _state.update { if (it.status.phase.isRunning) it else it.copy(mode = saved) }
        }
        scope.launch {
            val embedded = withContext(ioDispatcher) { attempt("read the transport") { gateway.isEmbedded() } } ?: true
            _state.update { it.copy(isEmbedded = embedded) }
            readPaired()
        }
        scope.launch {
            gateway.sharing.collect { sharing ->
                val isRunning = sharing.status.phase.isRunning
                _state.update {
                    it.copy(
                        status = sharing.status,
                        runningMode = sharing.mode.takeIf { isRunning },
                        mode = if (isRunning && sharing.mode != null) sharing.mode else it.mode,
                        bytesUp = if (isRunning) it.bytesUp else 0,
                        bytesDown = if (isRunning) it.bytesDown else 0,
                    )
                }
                // The phone may have forgotten the pairing: the service found out while starting.
                if (sharing.status.end == TetherEnd.NEEDS_PAIRING) readPaired()
            }
        }
        scope.launch {
            gateway.pairing.collect { pairing ->
                _state.update { it.copy(pairing = pairing) }
                if (pairing == PairingState.DONE) readPaired()
            }
        }
        if (gateway.isSupported) {
            scope.launch { gateway.shizuku.collect { state -> _state.update { it.copy(shizuku = state) } } }
        }
    }

    private suspend fun readPaired() {
        val isPaired = withContext(ioDispatcher) { attempt("read pairing") { gateway.isPaired() } } ?: false
        _state.update { it.copy(isPaired = isPaired) }
    }

    fun chooseMode(mode: TetherMode) {
        if (!_state.value.canChooseMode) return
        _state.update { it.copy(mode = mode) }
        scope.launch(ioDispatcher) { attempt("save the hotspot mode") { gateway.saveMode(mode) } }
    }

    fun start() {
        val current = _state.value
        if (!current.canStart) return
        scope.launch {
            if (current.mode == TetherMode.VPN) {
                withContext(ioDispatcher) { attempt("prepare the VPN for the hotspot") { gateway.prepareFullVpn() } }
            }
            attempt("start sharing") { gateway.start(current.mode) } ?: toastError(R.string.tim3_tether_end_failed)
        }
    }

    fun stop() {
        if (_state.value.canStop) attempt("stop sharing") { gateway.stop() }
    }

    fun resolveShizuku() {
        attempt("ask for Shizuku") { gateway.resolveShizuku() }
    }

    fun chooseTransport(embedded: Boolean) {
        if (!_state.value.canChooseTransport) return
        _state.update { it.copy(isEmbedded = embedded) }
        scope.launch(ioDispatcher) { attempt("save the transport") { gateway.setEmbedded(embedded) } }
    }

    /**
     * The one-time setup of the built-in starter; the screen then opens Android's settings.
     *
     * @return false when Android's Developer options have to be turned on first, on another settings screen.
     */
    fun startSetup(): Boolean {
        val isOff = attempt("read the developer setting") { gateway.isDeveloperOff() } ?: false
        val canNotify = attempt("read the notification setting") { gateway.canNotify() } ?: true
        _state.update { it.copy(isDeveloperOff = isOff, canNotify = canNotify) }
        if (isOff) return false
        attempt("start the setup") { gateway.startPairing() } ?: toastError(R.string.tim3_tether_end_failed)
        return true
    }

    /** The six digits of Android's pairing dialog, when they cannot be typed in a notification. */
    fun enterCode(code: String) {
        if (!_state.value.isPairing || code.length != PAIRING_CODE_LENGTH) return
        attempt("pass on the pairing code") { gateway.enterCode(code) }
    }

    /** Reads the traffic while the screen is in front; the caller cancels it when it is not. */
    suspend fun followTraffic() {
        while (true) {
            if (_state.value.status.phase == TetherPhase.ON) {
                val bytes = withContext(ioDispatcher) { attempt("read the hotspot traffic") { gateway.traffic() } }
                if (bytes != null && bytes.size == 2) _state.update { it.copy(bytesUp = bytes[0], bytesDown = bytes[1]) }
            }
            delay(TRAFFIC_INTERVAL_MS)
        }
    }

    private fun <T> attempt(operation: String, run: () -> T): T? = try {
        run()
    } catch (e: Exception) {
        gateway.logFailure(operation, e)
        null
    }

    companion object {
        const val TRAFFIC_INTERVAL_MS = 2_000L
    }
}
