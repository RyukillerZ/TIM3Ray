package com.v2ray.ang.hotspot

/** The helper logs under this name: `adb logcat -s TIM3Hotspot`. */
internal const val HELPER_LOG_TAG = "TIM3Hotspot"

/** Where the devices on the hotspot go out. Codes cross to the helper process: never renumber. */
enum class TetherMode(val code: Int) {
    /** Through the phone's VPN. Without a VPN the devices get nothing. */
    VPN(1),

    /** Straight over the phone's own data or Wi-Fi, without the VPN. */
    DIRECT(2);

    companion object {
        fun of(code: Int): TetherMode? = entries.firstOrNull { it.code == code }
    }
}

enum class TetherPhase(val code: Int) {
    OFF(0),
    STARTING(1),
    ON(2),

    /** The hotspot is on, but there is no VPN (or no phone data) to carry it: devices get nothing. */
    WAITING(3),
    STOPPING(4);

    val isRunning: Boolean get() = this != OFF

    companion object {
        fun of(code: Int): TetherPhase = entries.firstOrNull { it.code == code } ?: OFF
    }
}

/** Why sharing ended. */
enum class TetherEnd(val code: Int) {
    NONE(0),
    USER(1),

    /** No device was connected for a while. */
    IDLE(2),

    /** The hotspot was turned off in Android. */
    HOTSPOT_OFF(3),

    /** Android began to route the hotspot past TIM3Ray, so it was turned off. */
    BYPASSED(4),
    FAILED(5),

    /** The helper ended on its own; the hotspot is off. */
    HELPER_LOST(6),

    /** The hotspot could not be turned off: the user has to do it. */
    LEFT_ON(7),

    /** The built-in starter needs Wireless debugging once more: the phone was restarted. */
    NEEDS_WIRELESS(8),

    /** The phone no longer knows (or never knew) TIM3Ray's key. */
    NEEDS_PAIRING(9),

    /** Android does not let TIM3Ray turn USB debugging on: the user has to. */
    NEEDS_DEBUGGING(10),

    /** The user keeps a hotspot without devices on, but the phone turned it off. */
    PHONE_TIMER(11);

    companion object {
        fun of(code: Int): TetherEnd = entries.firstOrNull { it.code == code } ?: FAILED
    }
}

/** [detail] is technical text for a failure report, never shown as the main message. */
data class TetherStatus(
    val phase: TetherPhase = TetherPhase.OFF,
    val end: TetherEnd = TetherEnd.NONE,
    val clients: Int = 0,
    val detail: String = "",
)
