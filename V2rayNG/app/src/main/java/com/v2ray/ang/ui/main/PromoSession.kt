package com.v2ray.ang.ui.main

import com.v2ray.ang.handler.PromoDecision
import java.util.concurrent.atomic.AtomicBoolean

/**
 * When the main screen checks for a promo. Owned by [MainViewModel] (same lifetime as its promo
 * state); a plain class only so the whole flow can be tested without Android.
 *
 * - Checks run only while the VPN is up, so the promo is fetched through the tunnel and never pops
 *   before the user connects (or depends on internet outside the VPN).
 * - A new connect re-arms the popup: frequency "every" shows on every connect; the other
 *   frequencies are still decided by [PromoDecision.shouldShow].
 * - Opening the screen while already connected checks once; returning to it from recents checks
 *   again at most every [PromoDecision.RECHECK_MS].
 * - One check at a time. A request arriving while a check is still retrying is queued, not lost,
 *   and gets one more run if nothing was shown; several requests still give only one rerun.
 */
class PromoSession {

    enum class Event {
        /** The screen learned the VPN is on (opened while connected, or the tunnel came back). */
        VPN_RUNNING,
        /** A connect just succeeded. */
        NEW_CONNECT,
        /** The screen came back to the foreground. */
        FOREGROUND,
    }

    private val running = AtomicBoolean(false)
    private val pending = AtomicBoolean(false)

    /** A promo already popped for this connect / screen session; a new connect re-arms it. */
    @Volatile
    var shownThisSession = false
        private set

    /** When the last check started (0 = none yet). */
    @Volatile
    var lastCheckAt = 0L
        private set

    val isChecking: Boolean get() = running.get()

    /** Whether [event] should launch a check now. */
    fun request(event: Event, nowMillis: Long, vpnUp: Boolean, popupShowing: Boolean): Boolean {
        when (event) {
            Event.NEW_CONNECT -> shownThisSession = false
            Event.VPN_RUNNING -> Unit
            Event.FOREGROUND -> {
                if (!vpnUp || lastCheckAt <= 0L) return false
                if (!PromoDecision.shouldRecheckOnForeground(lastCheckAt, nowMillis, popupShowing || isChecking)) return false
                shownThisSession = false
            }
        }
        return !popupShowing && !shownThisSession
    }

    /** True when the caller may run a check now; false = one is running and this one is queued. */
    fun tryStart(nowMillis: Long): Boolean {
        if (shownThisSession) return false
        if (!running.compareAndSet(false, true)) {
            pending.set(true)
            // The running check may have finished between the two calls above; then start after all.
            if (!running.compareAndSet(false, true)) return false
        }
        pending.set(false)
        lastCheckAt = nowMillis
        return true
    }

    /** The running check is about to open a popup. */
    fun markShown() {
        shownThisSession = true
    }

    /**
     * Ends the running check. True when a request arrived during it and nothing was shown, so the
     * caller should run one more check.
     */
    fun finish(): Boolean {
        val again = pending.getAndSet(false) && !shownThisSession
        running.set(false)
        return again
    }
}
