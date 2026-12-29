package com.v2ray.ang.ui.main

/** TIM3Ray: what the connect button shows. Only [CONNECTING] may keep an animation running. */
enum class ConnectPhase { IDLE, CONNECTING, CONNECTED, FAILED }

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
        CONNECTED,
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

    /** The ring stops turning after this long even if the start is still going on. */
    const val SPIN_MAX_MS = 60_000L

    /** A service that is just being started has no receiver yet, so silence means nothing before this. */
    const val ABSENT_GRACE_MS = 10_000L

    fun next(phase: ConnectPhase, event: Event, connectingForMs: Long = 0L): ConnectPhase = when (event) {
        Event.REQUESTED, Event.STARTING -> ConnectPhase.CONNECTING
        Event.CONNECTED -> ConnectPhase.CONNECTED
        Event.FAILED -> ConnectPhase.FAILED
        Event.NOT_RUNNING -> when (phase) {
            // The service answers "not running" while its core is still being started, but not for a minute.
            ConnectPhase.CONNECTING -> if (connectingForMs < SPIN_MAX_MS) phase else ConnectPhase.IDLE
            ConnectPhase.CONNECTED -> ConnectPhase.IDLE
            else -> phase
        }
        // A failed start is followed by a stop; the failure stays on screen until the next attempt.
        Event.STOPPED -> if (phase == ConnectPhase.FAILED) phase else ConnectPhase.IDLE
        Event.SERVICE_ABSENT -> when (phase) {
            ConnectPhase.CONNECTING -> if (connectingForMs < ABSENT_GRACE_MS) phase else ConnectPhase.IDLE
            ConnectPhase.CONNECTED -> ConnectPhase.IDLE
            else -> phase
        }
    }

    /** Whether animations may run: not in battery saver, and not when the user removed animations. */
    fun motionAllowed(powerSave: Boolean, animatorsEnabled: Boolean): Boolean = !powerSave && animatorsEnabled
}
