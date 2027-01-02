package com.v2ray.ang.hotspot

import android.content.Context
import androidx.annotation.StringRes
import com.v2ray.ang.R

/** The words for a sharing state, the same on the screen and in the notification. */
object TetherText {

    fun line(context: Context, mode: TetherMode?, status: TetherStatus): String = when (status.phase) {
        TetherPhase.OFF -> context.getString(endText(status.end) ?: R.string.tim3_tether_state_off)
        TetherPhase.STARTING -> context.getString(R.string.tim3_tether_state_starting)
        TetherPhase.STOPPING -> context.getString(R.string.tim3_tether_state_stopping)
        TetherPhase.WAITING -> context.getString(
            if (mode == TetherMode.DIRECT) R.string.tim3_tether_state_waiting_data else R.string.tim3_tether_state_waiting_vpn
        )

        TetherPhase.ON -> {
            val name = context.getString(
                if (mode == TetherMode.DIRECT) R.string.tim3_tether_mode_direct else R.string.tim3_tether_mode_vpn
            )
            "$name · ${context.resources.getQuantityString(R.plurals.tim3_tether_devices, status.clients, status.clients)}"
        }
    }

    /** Why sharing ended, or null when there is nothing to say (the user turned it off). */
    @StringRes
    fun endText(end: TetherEnd): Int? = when (end) {
        TetherEnd.NONE, TetherEnd.USER -> null
        TetherEnd.IDLE -> R.string.tim3_tether_end_idle
        TetherEnd.HOTSPOT_OFF -> R.string.tim3_tether_end_hotspot_off
        TetherEnd.BYPASSED -> R.string.tim3_tether_end_bypassed
        TetherEnd.FAILED -> R.string.tim3_tether_end_failed
        TetherEnd.HELPER_LOST -> R.string.tim3_tether_end_helper_lost
        TetherEnd.LEFT_ON -> R.string.tim3_tether_end_left_on
        TetherEnd.NEEDS_WIRELESS -> R.string.tim3_tether_end_needs_wireless
        TetherEnd.NEEDS_PAIRING -> R.string.tim3_tether_end_needs_pairing
        TetherEnd.NEEDS_DEBUGGING -> R.string.tim3_tether_end_needs_debugging
        TetherEnd.PHONE_TIMER -> R.string.tim3_tether_end_phone_timer
    }

    /** The endings that also leave a notification: they happen by themselves and matter afterwards. */
    @StringRes
    fun endNotice(end: TetherEnd): Int? = when (end) {
        TetherEnd.BYPASSED, TetherEnd.HELPER_LOST, TetherEnd.LEFT_ON, TetherEnd.PHONE_TIMER -> endText(end)
        else -> null
    }
}
