package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.RealPingResult

sealed class MainServiceEvent {
    /** TIM3Ray: the VPN is up. [works]: whether its last test came through, null when there was none yet. */
    data class StateRunning(val works: Boolean?) : MainServiceEvent()

    /** TIM3Ray: the running VPN began or stopped to carry traffic. */
    data class TunnelChanged(val works: Boolean) : MainServiceEvent()
    data object StateNotRunning : MainServiceEvent()

    /** TIM3Ray: the service is starting (or restarting) and has not reported a connection yet. */
    data object StateStarting : MainServiceEvent()

    /** TIM3Ray: nothing answered [MainDataSource.checkServiceState], so no VPN process is running. */
    data object ServiceAbsent : MainServiceEvent()
    data object StateStartSuccess : MainServiceEvent()
    data class StateStartFailure(val message: String? = null) : MainServiceEvent()
    data object StateStopSuccess : MainServiceEvent()

    /** TIM3Ray auto-switch: the core moved to another config; the list re-reads the selection. */
    data object ServerSwitched : MainServiceEvent()
    data class MeasureDelayResult(val result: ConnectionTestResult, val requestId: String) : MainServiceEvent()
    data class MeasureDelayCancelled(val requestId: String) : MainServiceEvent()
    data class MeasureConfigSuccess(val result: RealPingResult, val requestId: String) : MainServiceEvent()
    data class MeasureConfigNotify(val progress: String, val requestId: String) : MainServiceEvent()
    data class MeasureConfigFinish(val requestId: String) : MainServiceEvent()
    data class MeasureConfigCancelled(val requestId: String) : MainServiceEvent()
}
