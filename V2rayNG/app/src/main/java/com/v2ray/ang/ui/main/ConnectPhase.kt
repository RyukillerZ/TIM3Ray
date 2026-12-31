package com.v2ray.ang.ui.main

/** TIM3Ray: what the connect button shows. "Connected" is only said once a request came through the VPN. */
enum class ConnectPhase {
    IDLE,
    CONNECTING,

    /** The VPN is up; a request through it is under way. */
    CHECKING,
    CONNECTED,

    /** The VPN is up, but nothing comes through it. */
    NO_INTERNET,
    FAILED;

    /** The VPN is up, whether or not the config carries anything. */
    val isRunning: Boolean get() = this == CHECKING || this == CONNECTED || this == NO_INTERNET

    /** The button stops the VPN; while connecting too, so that a start can be cancelled. */
    val isStop: Boolean get() = isRunning || this == CONNECTING
}

/**
 * TIM3Ray: how service events move the connect button from one [ConnectPhase] to the next.
 * Pure, so every transition is covered by a JVM test.
 */
object ConnectPhasePolicy {

    enum class Event {
        /** The user asked for a connection on this screen. */
        REQUESTED,

        /** The service says it is starting, or it is restarting. */
        STARTING,

        /** The VPN came up. Whether its config works has to be seen. */
        STARTED,

        /** The VPN is up and nothing was sent through it yet: another screen or the phone started it. */
        UNCHECKED,

        /** A request came through the VPN. */
        WORKS,

        /** No request came through the VPN. */
        NO_TRAFFIC,
        NOT_RUNNING,
        FAILED,
        STOPPED,

        /** Nothing answered: the VPN process is not there. */
        SERVICE_ABSENT,
    }

    /**
     * When to ask the service whether it is still there while connecting: a start that ends without
     * a message (for example a refused VPN interface) must not leave the button on "Connecting".
     */
    val CHECK_AT_MS = longArrayOf(12_000L, 60_000L)

    /** After this long, "not running" ends the wait even if the start may still be going on. */
    const val CONNECTING_MAX_MS = 60_000L

    /** A service that is just being started has no receiver yet, so silence means nothing before this. */
    const val ABSENT_GRACE_MS = 10_000L

    fun next(phase: ConnectPhase, event: Event, connectingForMs: Long = 0L): ConnectPhase = when (event) {
        Event.REQUESTED, Event.STARTING -> ConnectPhase.CONNECTING
        Event.STARTED -> ConnectPhase.CHECKING
        Event.UNCHECKED -> if (phase.isRunning) phase else ConnectPhase.CHECKING
        Event.WORKS -> ConnectPhase.CONNECTED
        Event.NO_TRAFFIC -> ConnectPhase.NO_INTERNET
        Event.FAILED -> ConnectPhase.FAILED
        Event.NOT_RUNNING -> when {
            // The service answers "not running" while its core is still being started, but not for a minute.
            phase == ConnectPhase.CONNECTING -> if (connectingForMs < CONNECTING_MAX_MS) phase else ConnectPhase.IDLE
            phase.isRunning -> ConnectPhase.IDLE
            else -> phase
        }
        // A failed start is followed by a stop; the failure stays on screen until the next attempt.
        Event.STOPPED -> if (phase == ConnectPhase.FAILED) phase else ConnectPhase.IDLE
        Event.SERVICE_ABSENT -> when {
            phase == ConnectPhase.CONNECTING -> if (connectingForMs < ABSENT_GRACE_MS) phase else ConnectPhase.IDLE
            phase.isRunning -> ConnectPhase.IDLE
            else -> phase
        }
    }

    // ── The one check after the VPN came up ──

    /** The service tests two addresses, 12 s each; after this it is not going to answer. */
    const val CHECK_LIMIT_MS = 30_000L
    const val CHECK_AGAIN_AFTER_MS = 1_500L
    private const val CHECK_TRIES = 3
    private const val QUICK_FAILURE_MS = 4_000L

    /**
     * Whether a check without success is made again after [CHECK_AGAIN_AFTER_MS] before the screen says
     * "no internet". [tookMs]: null when it was cut off, as by a core that is just being reloaded. A failure
     * at once may only mean that the VPN is not quite there; one that took its time is an answer.
     */
    fun checksAgain(tries: Int, tookMs: Long?): Boolean =
        tries < CHECK_TRIES && (tookMs == null || (tries == 1 && tookMs < QUICK_FAILURE_MS))
}
