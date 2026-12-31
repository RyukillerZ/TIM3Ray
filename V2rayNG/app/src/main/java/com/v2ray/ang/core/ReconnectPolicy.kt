package com.v2ray.ang.core

import kotlin.math.min

/**
 * TIM3Ray auto-reconnect decisions, kept free of Android and native types so they run in JVM tests.
 *
 * CoreServiceManager owns the watchdog lifecycle (scope, scheduling, reload); this object only
 * decides what a probe result means and when to probe next. It is a separate object because
 * CoreServiceManager constructs the native core controller on first use and cannot be loaded in
 * a JVM test.
 *
 * Battery rules: there is no periodic probing while the screen is off and the tunnel is healthy.
 * A failing tunnel keeps being retried with back-off, and with the screen off only for a bounded
 * number of attempts; after that a screen-on or network event starts probing again.
 */
object ReconnectPolicy {

    /** Probe interval while the screen is on and the last probe succeeded. */
    const val HEALTHY_INTERVAL_MS = 180_000L

    /** Delay before verifying the tunnel after the screen turns on, the network returns, or a reload. */
    const val VERIFY_DELAY_MS = 5_000L

    /** Consecutive failed probes before the core is reloaded; one miss can be a slow server. */
    const val FAILURES_BEFORE_RELOAD = 2

    /** Back-off between probes while failing, indexed by consecutive failures - 1. */
    val FAILURE_BACKOFF_MS = longArrayOf(10_000L, 30_000L, 60_000L, 120_000L, 300_000L)

    data class Outcome(
        /** Consecutive failures after this probe. */
        val failures: Int,
        /** Whether the core should be reloaded now. */
        val reload: Boolean,
    )

    /**
     * Interprets one probe.
     *
     * @param coreRunning false when the core stopped while the service is still up (a failed
     *   reload): traffic is black-holed, so it is restarted without waiting for a second miss.
     * @param probeSucceeded whether a request through the tunnel completed.
     * @param networkAvailable whether Android reports an upstream network. Without one a failure
     *   says nothing about the tunnel, so neither the failure count nor a reload changes.
     */
    fun onProbeResult(
        coreRunning: Boolean,
        probeSucceeded: Boolean,
        networkAvailable: Boolean,
        failuresBefore: Int,
    ): Outcome {
        if (coreRunning && probeSucceeded) return Outcome(failures = 0, reload = false)
        if (!networkAvailable) return Outcome(failures = failuresBefore, reload = false)
        val failures = failuresBefore + 1
        val reload = !coreRunning || failures >= FAILURES_BEFORE_RELOAD
        return Outcome(failures = failures, reload = reload)
    }

    /**
     * Delay before the next scheduled probe, or null to stop probing until the next trigger
     * (screen on, network regained, or a handover).
     */
    fun nextProbeDelayMs(failures: Int, screenOn: Boolean): Long? {
        if (failures <= 0) return if (screenOn) HEALTHY_INTERVAL_MS else null
        if (!screenOn && failures > FAILURE_BACKOFF_MS.size) return null
        return FAILURE_BACKOFF_MS[min(failures, FAILURE_BACKOFF_MS.size) - 1]
    }

    /**
     * Whether Android has to hear again which network carries the VPN. Its capabilities change with every
     * change of signal; since Android 10 the system passes those on to the VPN itself.
     */
    fun <T> announcesAgain(announced: T?, current: T, sdk: Int): Boolean = announced != current || sdk < 29

    /** What a network callback means for the tunnel. */
    enum class NetworkEvent {
        /** First network seen after registering: nothing to recover. */
        INITIAL,

        /** The upstream switched to another network: sockets to the server are stale, reload. */
        HANDOVER,

        /** The same network came back after it was lost: verify the tunnel. */
        REGAINED,

        /** A repeated announcement of the current network. */
        UNCHANGED,
    }

    /**
     * Classifies an onAvailable callback. Generic so it can be tested without android.net.Network.
     *
     * @param previous the upstream before this callback, null if none was seen yet.
     * @param lostSinceAvailable whether onLost was reported for the upstream since it became available.
     */
    fun <T> classifyAvailable(previous: T?, current: T, lostSinceAvailable: Boolean): NetworkEvent = when {
        previous == null -> NetworkEvent.INITIAL
        previous != current -> NetworkEvent.HANDOVER
        lostSinceAvailable -> NetworkEvent.REGAINED
        else -> NetworkEvent.UNCHANGED
    }
}
