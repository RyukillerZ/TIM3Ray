package com.v2ray.ang.hotspot

import java.io.File

/**
 * Android's own timer that turns off a hotspot without devices ("Turn off hotspot automatically" in the
 * phone's settings). While TIM3Ray shares, it follows what the user chose in TIM3Ray; afterwards it is as
 * the user left it. It counts a sleeping phone's time too, which a timer of ours could only do by waking it.
 *
 * [marker] holds the user's own setting while it is changed, so that it also comes back after the helper
 * was killed: at the next hotspot.
 *
 * @param read null when it cannot be told
 * @param write whether Android took it
 */
internal class PhoneTimer(
    private val marker: File,
    private val read: () -> Boolean?,
    private val write: (Boolean) -> Boolean,
) {
    /** @return whether the timer now is as wanted. */
    fun set(isOn: Boolean): Boolean {
        val now = read() ?: return false
        if (now == isOn) return true
        val isFirstChange = !marker.exists()
        // Before the change: without the note the user's setting could not come back.
        if (isFirstChange) marker.writeText(if (now) ON else OFF)
        if (write(isOn)) return true
        if (isFirstChange) marker.delete()
        return false
    }

    fun restore() {
        if (!marker.exists()) return
        val own = marker.readText().trim() == ON
        if (read() == own || write(own)) marker.delete()
    }

    private companion object {
        const val ON = "1"
        const val OFF = "0"
    }
}
