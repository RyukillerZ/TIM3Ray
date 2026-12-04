package com.v2ray.ang.ui

/**
 * TIM3Ray: counts quick taps for the hidden admin switch (like Android's "tap build number").
 * [onTap] returns true on the [required]th tap made within [windowMs] of the first one, then
 * starts over. A slower tap starts a fresh count.
 */
class SecretTapCounter(
    private val required: Int = 7,
    private val windowMs: Long = 3_000L,
) {
    private var count = 0
    private var firstTapAt = 0L

    fun onTap(nowMs: Long): Boolean {
        if (count == 0 || nowMs - firstTapAt > windowMs) {
            count = 0
            firstTapAt = nowMs
        }
        count++
        if (count >= required) {
            count = 0
            return true
        }
        return false
    }
}
