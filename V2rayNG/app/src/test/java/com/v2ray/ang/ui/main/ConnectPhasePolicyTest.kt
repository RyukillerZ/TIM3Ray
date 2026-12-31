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
        assertEquals(ConnectPhase.CHECKING, run(Event.REQUESTED, Event.STARTING, Event.STARTED))
        assertEquals(ConnectPhase.CONNECTED, run(Event.REQUESTED, Event.STARTING, Event.STARTED, Event.WORKS))
        assertEquals(ConnectPhase.IDLE, run(Event.REQUESTED, Event.STARTED, Event.WORKS, Event.STOPPED))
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
        assertEquals(ConnectPhase.CONNECTED, run(Event.FAILED, Event.STARTED, Event.WORKS))
    }

    @Test
    fun restart_goesThroughConnecting() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.WORKS, Event.STARTING))
        assertEquals(ConnectPhase.CONNECTED, run(Event.WORKS, Event.STARTING, Event.STARTING, Event.STARTED, Event.WORKS))
    }

    @Test
    fun notRunningAnswer_duringAStart_isNotTheEnd() {
        assertEquals(ConnectPhase.CONNECTING, run(Event.REQUESTED, Event.NOT_RUNNING))
        assertEquals(ConnectPhase.IDLE, run(Event.WORKS, Event.NOT_RUNNING))
        // the last check must be able to end it
        assertEquals(
            ConnectPhase.IDLE,
            ConnectPhasePolicy.next(ConnectPhase.CONNECTING, Event.NOT_RUNNING, ConnectPhasePolicy.CHECK_AT_MS.last()),
        )
    }

    @Test
    fun serviceGone_connectedScreenIsCorrected() {
        assertEquals(ConnectPhase.IDLE, run(Event.WORKS, Event.SERVICE_ABSENT))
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
    fun everyCheck_isAfterTheGrace_andTheLastOneCanEndTheWait() {
        assertTrue(ConnectPhasePolicy.CHECK_AT_MS.all { it >= ConnectPhasePolicy.ABSENT_GRACE_MS })
        assertEquals(ConnectPhasePolicy.CONNECTING_MAX_MS, ConnectPhasePolicy.CHECK_AT_MS.last())
    }

    @Test
    fun aConfigThatCarriesNothing_isNeverConnected_untilItWorks() {
        assertEquals(ConnectPhase.NO_INTERNET, run(Event.REQUESTED, Event.STARTED, Event.NO_TRAFFIC))
        assertEquals(ConnectPhase.CONNECTED, run(Event.STARTED, Event.NO_TRAFFIC, Event.WORKS))
        assertEquals(ConnectPhase.NO_INTERNET, run(Event.STARTED, Event.WORKS, Event.NO_TRAFFIC))
        assertEquals(ConnectPhase.IDLE, run(Event.STARTED, Event.NO_TRAFFIC, Event.STOPPED))
        assertEquals(ConnectPhase.IDLE, run(Event.STARTED, Event.NO_TRAFFIC, Event.SERVICE_ABSENT))
        assertEquals(ConnectPhase.IDLE, run(Event.STARTED, Event.NOT_RUNNING))
    }

    @Test
    fun aVpnStartedElsewhere_isCheckedOnce_notEachTimeTheScreenOpens() {
        assertEquals(ConnectPhase.CHECKING, run(Event.UNCHECKED))
        assertEquals(ConnectPhase.CONNECTED, run(Event.UNCHECKED, Event.WORKS, Event.UNCHECKED))
        assertEquals(ConnectPhase.NO_INTERNET, run(Event.UNCHECKED, Event.NO_TRAFFIC, Event.UNCHECKED))
    }

    @Test
    fun theButton_stopsWhateverIsUpOrComingUp() {
        val stops = ConnectPhase.entries.filter { it.isStop }
        assertEquals(listOf(ConnectPhase.CONNECTING, ConnectPhase.CHECKING, ConnectPhase.CONNECTED, ConnectPhase.NO_INTERNET), stops)
        assertEquals(stops - ConnectPhase.CONNECTING, ConnectPhase.entries.filter { it.isRunning })
    }

    @Test
    fun aCheckThatFailsAtOnce_isMadeAgain_aSlowOneIsAnAnswer() {
        assertTrue(ConnectPhasePolicy.checksAgain(tries = 1, tookMs = 200))
        assertFalse(ConnectPhasePolicy.checksAgain(tries = 1, tookMs = 12_000))
        assertFalse(ConnectPhasePolicy.checksAgain(tries = 2, tookMs = 200))
    }

    @Test
    fun aCheckThatIsCutOff_isMadeAgain_butNotForEver() {
        assertTrue(ConnectPhasePolicy.checksAgain(tries = 1, tookMs = null))
        assertTrue(ConnectPhasePolicy.checksAgain(tries = 2, tookMs = null))
        assertFalse(ConnectPhasePolicy.checksAgain(tries = 3, tookMs = null))
    }

    @Test
    fun theCheckWaitsLongerThanTheServiceCanTake() {
        assertTrue(ConnectPhasePolicy.CHECK_LIMIT_MS > 2 * 12_000L)
    }
}
