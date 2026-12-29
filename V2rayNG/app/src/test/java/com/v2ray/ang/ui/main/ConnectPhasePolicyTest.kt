package com.v2ray.ang.ui.main

import com.v2ray.ang.ui.main.ConnectPhasePolicy.Event
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectPhasePolicyTest {

    private fun run(vararg events: Event): ConnectPhase =
        events.fold(ConnectPhase.IDLE) { phase, event -> ConnectPhasePolicy.next(phase, event) }

    @Test
    fun normalConnectAndDisconnect() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.REQUESTED))
        assertEquals(ConnectPhase.CONNECTING, run(Event.REQUESTED, Event.STARTING))
        assertEquals(ConnectPhase.CONNECTED, run(Event.REQUESTED, Event.STARTING, Event.CONNECTED))
        assertEquals(ConnectPhase.IDLE, run(Event.REQUESTED, Event.CONNECTED, Event.STOPPED))
    }

    @Test
    fun startFromElsewhere_showsConnectingWithoutATapHere() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.STARTING))
    }

    @Test
    fun cancelWhileConnecting_goesIdle() {
        assertEquals(ConnectPhase.IDLE, run(Event.REQUESTED, Event.STARTING, Event.STOPPED))
    }

    @Test
    fun failure_staysOnScreenThroughTheStopThatFollows_untilTheNextTry() {
        assertEquals(ConnectPhase.FAILED, run(Event.REQUESTED, Event.FAILED, Event.STOPPED, Event.NOT_RUNNING))
        assertEquals(ConnectPhase.CONNECTING, run(Event.REQUESTED, Event.FAILED, Event.STOPPED, Event.REQUESTED))
        assertEquals(ConnectPhase.CONNECTED, run(Event.FAILED, Event.CONNECTED))
    }

    @Test
    fun restart_goesThroughConnecting() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.CONNECTED, Event.STARTING))
        assertEquals(ConnectPhase.CONNECTED, run(Event.CONNECTED, Event.STARTING, Event.STARTING, Event.CONNECTED))
    }

    @Test
    fun notRunningAnswer_duringAStart_isNotTheEnd() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.REQUESTED, Event.NOT_RUNNING))
        assertEquals(ConnectPhase.IDLE, run(Event.CONNECTED, Event.NOT_RUNNING))
        // the last check must be able to end it
        assertEquals(
            ConnectPhase.IDLE,
            ConnectPhasePolicy.next(ConnectPhase.CONNECTING, Event.NOT_RUNNING, ConnectPhasePolicy.CHECK_AT_MS.last()),
        )
    }

    @Test
    fun serviceGone_connectedScreenIsCorrected() {
        assertEquals(ConnectPhase.IDLE, run(Event.CONNECTED, Event.SERVICE_ABSENT))
        assertEquals(ConnectPhase.FAILED, run(Event.FAILED, Event.SERVICE_ABSENT))
        assertEquals(ConnectPhase.IDLE, run(Event.SERVICE_ABSENT))
    }

    @Test
    fun serviceGone_whileConnecting_countsOnlyAfterTheGraceTime() {
        val grace = ConnectPhasePolicy.ABSENT_GRACE_MS
        assertEquals(ConnectPhase.CONNECTING, ConnectPhasePolicy.next(ConnectPhase.CONNECTING, Event.SERVICE_ABSENT, grace - 1))
        assertEquals(ConnectPhase.IDLE, ConnectPhasePolicy.next(ConnectPhase.CONNECTING, Event.SERVICE_ABSENT, grace))
    }

    @Test
    fun everyCheck_isAfterTheGrace_andTheRingStopsByTheLastOne() {
        assertTrue(ConnectPhasePolicy.CHECK_AT_MS.all { it >= ConnectPhasePolicy.ABSENT_GRACE_MS })
        assertEquals(ConnectPhasePolicy.SPIN_MAX_MS, ConnectPhasePolicy.CHECK_AT_MS.last())
    }

    @Test
    fun motion_isOffInBatterySaverOrWithAnimationsRemoved() {
        assertTrue(ConnectPhasePolicy.motionAllowed(powerSave = false, animatorsEnabled = true))
        assertFalse(ConnectPhasePolicy.motionAllowed(powerSave = true, animatorsEnabled = true))
        assertFalse(ConnectPhasePolicy.motionAllowed(powerSave = false, animatorsEnabled = false))
    }
}
