package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.handler.PromoDecision
import com.v2ray.ang.ui.main.PromoSession.Event
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromoSessionTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val myt = 8 * hour
    private val t0 = 1796349600000L // Fri 4 Dec 2026 10:00 MYT

    /**
     * One phone running the same steps as MainViewModel.loadPromo: the promo can be fetched only
     * through the tunnel (VPN up) or over internet outside the VPN. A shown promo stays open until
     * [close]; the phone remembers when it last showed it, like PromoManager.setLastShown.
     */
    private class Phone(val frequency: String, var internetOutsideVpn: Boolean, val gapMinutes: Int? = null) {
        val session = PromoSession()
        var vpnUp = false
        var popupOpen = false
        var shownCount = 0
        var fetches = 0
        private var lastShown: PromoDecision.LastShown? = null

        fun event(e: Event, now: Long) {
            if (session.request(e, now, vpnUp, popupOpen)) check(now)
        }

        fun check(now: Long) {
            if (!session.tryStart(now)) return
            fetches++
            val reachable = vpnUp || internetOutsideVpn
            val promo = if (reachable) PromoConfig(id = "ad1", active = true, frequency = frequency, gapMinutes = gapMinutes) else null
            if (PromoDecision.shouldShow(promo, null, lastShown, now, 8 * 3_600_000L)) {
                session.markShown()
                popupOpen = true
                shownCount++
                lastShown = PromoDecision.LastShown("ad1", now)
            }
            if (session.finish()) check(now)
        }

        fun connect(now: Long) { vpnUp = true; event(Event.NEW_CONNECT, now) }
        fun disconnect() { vpnUp = false }
        fun close() { popupOpen = false }
    }

    @Test
    fun initialState_noCheckYet() {
        val s = PromoSession()
        assertFalse(s.shownThisSession)
        assertFalse(s.isChecking)
        assertEquals(0L, s.lastCheckAt)
    }

    @Test
    fun withInternet_appOpenWithVpnOff_showsNothingUntilConnect() {
        val p = Phone("every", internetOutsideVpn = true)
        // Opening the screen with the VPN off sends no VPN event: nothing pops before connecting.
        p.event(Event.FOREGROUND, t0)
        assertEquals(0, p.shownCount)
        assertEquals(0, p.fetches)
        p.connect(t0 + minute)
        assertEquals(1, p.shownCount)
    }

    @Test
    fun withoutInternet_promoShowsRightAfterConnect_throughTheTunnel() {
        val p = Phone("every", internetOutsideVpn = false)
        p.event(Event.FOREGROUND, t0)
        assertEquals(0, p.fetches) // no wasted fetch while there is no internet
        p.connect(t0 + minute)
        assertEquals(1, p.shownCount)
    }

    @Test
    fun every_showsOnEveryConnect() {
        val p = Phone("every", internetOutsideVpn = false)
        p.connect(t0); p.close(); p.disconnect()
        p.connect(t0 + 5 * minute); p.close(); p.disconnect()
        p.connect(t0 + 10 * minute)
        assertEquals(3, p.shownCount)
    }

    @Test
    fun everyWithSixHourGap_reconnectsAndServerSwitchesWithinTheGapShowNothing() {
        val p = Phone("every", internetOutsideVpn = false, gapMinutes = 360)
        p.connect(t0); p.close(); p.disconnect()
        p.connect(t0 + 5 * minute); p.disconnect()       // reconnect
        p.connect(t0 + 2 * hour)                         // server switch = reconnect
        p.event(Event.FOREGROUND, t0 + 3 * hour)         // back from recents
        assertEquals(1, p.shownCount)
        p.disconnect(); p.connect(t0 + 6 * hour)         // gap over
        assertEquals(2, p.shownCount)
    }

    @Test
    fun every_newConnectWhilePopupIsOpen_doesNotStackASecondPopup() {
        val p = Phone("every", internetOutsideVpn = true)
        p.connect(t0)
        p.disconnect(); p.connect(t0 + minute) // popup still open
        assertEquals(1, p.shownCount)
    }

    @Test
    fun daily_onceADay_evenWithManyConnects() {
        val p = Phone("daily", internetOutsideVpn = true)
        p.connect(t0); p.close(); p.disconnect()
        p.connect(t0 + hour); p.disconnect()
        p.connect(t0 + 10 * hour) // 20:00 same day
        assertEquals(1, p.shownCount)
        p.disconnect(); p.connect(t0 + 24 * hour) // next day
        assertEquals(2, p.shownCount)
    }

    @Test
    fun once_onlyTheFirstConnect() {
        val p = Phone("once", internetOutsideVpn = true)
        p.connect(t0); p.close(); p.disconnect()
        p.connect(t0 + hour); p.disconnect()
        p.connect(t0 + 72 * hour)
        assertEquals(1, p.shownCount)
    }

    @Test
    fun openingTheScreenWhileConnected_checksOncePerSession() {
        val p = Phone("every", internetOutsideVpn = false)
        p.vpnUp = true
        p.event(Event.VPN_RUNNING, t0)
        assertEquals(1, p.shownCount)
        p.close()
        p.event(Event.VPN_RUNNING, t0 + minute) // tunnel recovered, same session: no second popup
        assertEquals(1, p.shownCount)
    }

    @Test
    fun returningFromRecents_rechecksOnlyWhileConnected_andAfterThirtyMinutes() {
        val p = Phone("every", internetOutsideVpn = true)
        p.connect(t0); p.close()
        p.event(Event.FOREGROUND, t0 + 29 * minute)
        assertEquals(1, p.shownCount)
        p.event(Event.FOREGROUND, t0 + 30 * minute)
        assertEquals(2, p.shownCount)
        p.close(); p.disconnect()
        p.event(Event.FOREGROUND, t0 + 5 * hour) // VPN off: no check
        assertEquals(2, p.shownCount)
    }

    @Test
    fun connectArrivingWhileACheckIsRetrying_isQueuedAndRunsAgain() {
        val s = PromoSession()
        assertTrue(s.request(Event.VPN_RUNNING, t0, vpnUp = true, popupShowing = false))
        assertTrue(s.tryStart(t0))                       // check 1 running, still failing
        assertTrue(s.request(Event.NEW_CONNECT, t0 + 1, vpnUp = true, popupShowing = false))
        assertFalse(s.tryStart(t0 + 1))                  // queued, not lost
        assertTrue(s.finish())                           // nothing shown -> run once more
        assertTrue(s.tryStart(t0 + 2))
        assertFalse(s.finish())                          // no new request -> stop
    }

    @Test
    fun queuedRequest_isDropped_whenTheRunningCheckShowedThePromo() {
        val s = PromoSession()
        assertTrue(s.tryStart(t0))
        assertFalse(s.tryStart(t0 + 1))
        s.markShown()
        assertFalse(s.finish())
        assertFalse(s.isChecking)
    }

    @Test
    fun manyRequestsDuringOneCheck_giveOnlyOneRerun() {
        val s = PromoSession()
        assertTrue(s.tryStart(t0))
        repeat(5) { assertFalse(s.tryStart(t0 + it)) }
        assertTrue(s.finish())
        assertTrue(s.tryStart(t0 + 10))
        assertFalse(s.finish())
    }
}
