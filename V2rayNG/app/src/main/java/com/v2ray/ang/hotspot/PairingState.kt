package com.v2ray.ang.hotspot

import androidx.annotation.StringRes
import com.v2ray.ang.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Android's pairing codes have six digits. */
const val PAIRING_CODE_LENGTH = 6

/** How far the one-time setup of the built-in starter is, and its words for the screen and the notification. */
enum class PairingState(@StringRes val text: Int) {
    OFF(R.string.tim3_pair_searching),

    /** Waiting for the user to open Android's pairing dialog. */
    SEARCHING(R.string.tim3_pair_searching),

    /** The dialog is open: its code can be typed in the notification. */
    CODE_WANTED(R.string.tim3_pair_code_wanted),
    WORKING(R.string.tim3_pair_working),
    DONE(R.string.tim3_pair_done),

    /** Done too, but USB debugging is still on: Android would not let TIM3Ray turn it on again. */
    DONE_LEFT_ON(R.string.tim3_pair_done_left_on),

    /** The code was wrong or came too late. Still searching: the next dialog has a new code. */
    WRONG_CODE(R.string.tim3_pair_wrong),

    /** Nobody opened the dialog for a while. */
    TIMED_OUT(R.string.tim3_pair_timed_out);

    val isDone: Boolean get() = this == DONE || this == DONE_LEFT_ON
}

/** What [PairingService] is doing, for the screens of the same process. */
internal object PairingCenter {
    private val _state = MutableStateFlow(PairingState.OFF)
    val state: StateFlow<PairingState> = _state.asStateFlow()

    fun publish(state: PairingState) {
        _state.value = state
    }
}
