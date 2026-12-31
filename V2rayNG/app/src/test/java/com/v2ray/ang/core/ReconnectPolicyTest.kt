package com.v2ray.ang.core

import com.v2ray.ang.core.ReconnectPolicy.NetworkEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReconnectPolicyTest {

    @Test
    fun successResetsFailuresWithoutReload() {
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = true, probeSucceeded = true, networkAvailable = true, failuresBefore = 3)
        assertEquals(ReconnectPolicy.Outcome(failures = 0, reload = false), outcome)
    }

    @Test
    fun firstFailureWaitsForASecondProbe() {
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = true, probeSucceeded = false, networkAvailable = true, failuresBefore = 0)
        assertEquals(ReconnectPolicy.Outcome(failures = 1, reload = false), outcome)
    }

    @Test
    fun secondConsecutiveFailureReloads() {
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = true, probeSucceeded = false, networkAvailable = true, failuresBefore = 1)
        assertEquals(ReconnectPolicy.Outcome(failures = 2, reload = true), outcome)
    }

    @Test
    fun failureWithoutNetworkChangesNothing() {
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = true, probeSucceeded = false, networkAvailable = false, failuresBefore = 1)
        assertEquals(ReconnectPolicy.Outcome(failures = 1, reload = false), outcome)
    }

    @Test
    fun stoppedCoreIsRelaunchedOnFirstProbe() {
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = false, probeSucceeded = false, networkAvailable = true, failuresBefore = 0)
        assertEquals(ReconnectPolicy.Outcome(failures = 1, reload = true), outcome)
    }

    @Test
    fun stoppedCoreWaitsForNetwork() {
        // Building the config resolves server names, so a relaunch without a network would fail too.
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = false, probeSucceeded = false, networkAvailable = false, failuresBefore = 0)
        assertEquals(ReconnectPolicy.Outcome(failures = 0, reload = false), outcome)
    }

    @Test
    fun stoppedCoreIsNeverHealthyEvenIfProbeFlagged() {
        // A probe cannot succeed through a stopped core; the flag combination must still reload.
        val outcome = ReconnectPolicy.onProbeResult(coreRunning = false, probeSucceeded = true, networkAvailable = true, failuresBefore = 0)
        assertEquals(ReconnectPolicy.Outcome(failures = 1, reload = true), outcome)
    }

    @Test
    fun healthyProbesOnlyWhileScreenOn() {
        assertEquals(ReconnectPolicy.HEALTHY_INTERVAL_MS, ReconnectPolicy.nextProbeDelayMs(failures = 0, screenOn = true))
        assertNull(ReconnectPolicy.nextProbeDelayMs(failures = 0, screenOn = false))
    }

    @Test
    fun failingProbesBackOffAndCap() {
        val backoff = ReconnectPolicy.FAILURE_BACKOFF_MS
        backoff.forEachIndexed { index, expected ->
            assertEquals(expected, ReconnectPolicy.nextProbeDelayMs(failures = index + 1, screenOn = true))
            assertEquals(expected, ReconnectPolicy.nextProbeDelayMs(failures = index + 1, screenOn = false))
        }
        // Screen on: keeps retrying at the cap.
        assertEquals(backoff.last(), ReconnectPolicy.nextProbeDelayMs(failures = backoff.size + 4, screenOn = true))
        // Screen off: gives up after the back-off sequence until a screen or network event.
        assertNull(ReconnectPolicy.nextProbeDelayMs(failures = backoff.size + 1, screenOn = false))
    }

    @Test
    fun classifiesNetworkCallbacks() {
        assertEquals(NetworkEvent.INITIAL, ReconnectPolicy.classifyAvailable(null, "wifi", lostSinceAvailable = false))
        assertEquals(NetworkEvent.HANDOVER, ReconnectPolicy.classifyAvailable("cell", "wifi", lostSinceAvailable = false))
        assertEquals(NetworkEvent.HANDOVER, ReconnectPolicy.classifyAvailable("cell", "wifi", lostSinceAvailable = true))
        assertEquals(NetworkEvent.REGAINED, ReconnectPolicy.classifyAvailable("cell", "cell", lostSinceAvailable = true))
        assertEquals(NetworkEvent.UNCHANGED, ReconnectPolicy.classifyAvailable("cell", "cell", lostSinceAvailable = false))
    }

    @Test
    fun aChangeOfSignal_isNotToldToAndroidAgain() {
        assertFalse(ReconnectPolicy.announcesAgain("wifi", "wifi", 29))
        assertTrue(ReconnectPolicy.announcesAgain("wifi", "cell", 29))
        assertTrue(ReconnectPolicy.announcesAgain(null, "wifi", 36))
        // Android 9 does not pass the capabilities on by itself
        assertTrue(ReconnectPolicy.announcesAgain("wifi", "wifi", 28))
    }
}
