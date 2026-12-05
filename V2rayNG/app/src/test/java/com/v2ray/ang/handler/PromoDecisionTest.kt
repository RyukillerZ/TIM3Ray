package com.v2ray.ang.handler

import com.v2ray.ang.dto.PromoConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromoDecisionTest {

    private fun promo(id: String? = "p1", active: Boolean = true, repeat: Boolean = false) =
        PromoConfig(id = id, active = active, title = "x", text = "y", repeat = repeat)

    @Test
    fun showsAnActivePromoNotYetDismissed() {
        assertTrue(PromoDecision.shouldShow(promo(), dismissedId = null))
        assertTrue(PromoDecision.shouldShow(promo(), dismissedId = "other"))
    }

    @Test
    fun hidesWhenNullInactiveBlankOrAlreadyDismissed() {
        assertFalse(PromoDecision.shouldShow(null, null))
        assertFalse(PromoDecision.shouldShow(promo(active = false), null))
        assertFalse(PromoDecision.shouldShow(promo(id = ""), null))
        assertFalse(PromoDecision.shouldShow(promo(id = null), null))
        assertFalse(PromoDecision.shouldShow(promo(id = "p1"), dismissedId = "p1"))
    }

    @Test
    fun repeatTrueShowsEvenAfterDismiss() {
        assertTrue(PromoDecision.shouldShow(promo(repeat = true), dismissedId = "p1"))
        assertTrue(PromoDecision.shouldShow(promo(repeat = true), dismissedId = null))
    }

    @Test
    fun repeatTrueStillHiddenWhenInactiveOrBlankId() {
        assertFalse(PromoDecision.shouldShow(promo(active = false, repeat = true), null))
        assertFalse(PromoDecision.shouldShow(promo(id = "", repeat = true), null))
    }

    // ---------- frequency ----------
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val myt = 8 * hour  // UTC+8
    private val now = 1796349600000L  // 2026-12-04T02:00Z = 10:00 MYT

    private fun freq(f: String, id: String = "p1") =
        PromoConfig(id = id, active = true, title = "x", text = "y", frequency = f)

    @Test
    fun frequencyEvery_alwaysShows_evenAfterDismissAndShown() {
        val last = PromoDecision.LastShown("p1", now - hour)
        assertTrue(PromoDecision.shouldShow(freq("every"), "p1", last, now, myt))
    }

    private fun every(gapMinutes: Int?, id: String = "p1") =
        PromoConfig(id = id, active = true, title = "x", frequency = "every", gapMinutes = gapMinutes)

    @Test
    fun frequencyEvery_withGap_waitsTheGapAfterTheLastShowing() {
        val sixHours = 360
        // First time on this phone: shows.
        assertTrue(PromoDecision.shouldShow(every(sixHours), null, null, now, myt))
        // Shown 5 h 59 min ago: not yet. 6 h ago: yes.
        assertFalse(PromoDecision.shouldShow(every(sixHours), null, PromoDecision.LastShown("p1", now - 6 * hour + 60_000L), now, myt))
        assertTrue(PromoDecision.shouldShow(every(sixHours), null, PromoDecision.LastShown("p1", now - 6 * hour), now, myt))
        // Another (new) promo is not held back by the old one's showing.
        assertTrue(PromoDecision.shouldShow(every(sixHours, id = "p2"), null, PromoDecision.LastShown("p1", now), now, myt))
    }

    @Test
    fun frequencyEvery_gapEdges_absentZeroHugeAndClockSetBack() {
        val justNow = PromoDecision.LastShown("p1", now - 60_000L)
        // Absent or 0 = no gap (promo.json from an older Worker).
        assertTrue(PromoDecision.shouldShow(every(null), null, justNow, now, myt))
        assertTrue(PromoDecision.shouldShow(every(0), null, justNow, now, myt))
        // Negative is treated as 0.
        assertTrue(PromoDecision.shouldShow(every(-30), null, justNow, now, myt))
        // A huge value is capped at 7 days, so the promo comes back after a week at most.
        assertEquals(PromoDecision.MAX_GAP_MINUTES * 60_000L, PromoDecision.gapMillis(every(Int.MAX_VALUE)))
        assertTrue(PromoDecision.shouldShow(every(Int.MAX_VALUE), null, PromoDecision.LastShown("p1", now - 7 * day), now, myt))
        // Phone clock set back before the last showing: not stuck, shows.
        assertTrue(PromoDecision.shouldShow(every(360), null, PromoDecision.LastShown("p1", now + hour), now, myt))
    }

    @Test
    fun frequencyOnce_showsUntilThisIdWasShown() {
        assertTrue(PromoDecision.shouldShow(freq("once"), null, null, now, myt))
        assertTrue(PromoDecision.shouldShow(freq("once"), null, PromoDecision.LastShown("other", now), now, myt))
        assertFalse(PromoDecision.shouldShow(freq("once"), null, PromoDecision.LastShown("p1", now - 30 * day), now, myt))
    }

    @Test
    fun frequencyDaily_followsLocalMidnight_notTwentyFourHours() {
        // Shown at 23:30 local yesterday, now 10:00 local today -> new day -> show.
        val lateYesterday = now - (10 * hour + 30 * 60_000L)
        assertTrue(PromoDecision.shouldShow(freq("daily"), null, PromoDecision.LastShown("p1", lateYesterday), now, myt))
        // Shown at 00:30 local today -> same day -> hide.
        val earlyToday = now - (9 * hour + 30 * 60_000L)
        assertFalse(PromoDecision.shouldShow(freq("daily"), null, PromoDecision.LastShown("p1", earlyToday), now, myt))
        assertTrue(PromoDecision.shouldShow(freq("daily"), null, null, now, myt))
    }

    @Test
    fun frequencyWeekly_waitsSevenDays() {
        assertFalse(PromoDecision.shouldShow(freq("weekly"), null, PromoDecision.LastShown("p1", now - 6 * day), now, myt))
        assertTrue(PromoDecision.shouldShow(freq("weekly"), null, PromoDecision.LastShown("p1", now - 7 * day), now, myt))
        assertTrue(PromoDecision.shouldShow(freq("weekly"), null, PromoDecision.LastShown("other", now), now, myt))
    }

    @Test
    fun frequencyWeekly_countsCalendarDays_soTheSameWeekdayAlwaysQualifies() {
        // now = Fri 4 Dec 10:00 MYT. Shown last Friday at 21:00 (only 6 d 13 h ago): the same
        // weekday again must qualify, or a "weekly + Friday only" promo skips this whole week.
        val lastFriday9pm = now - 7 * day + 11 * hour
        assertTrue(PromoDecision.shouldShow(freq("weekly"), null, PromoDecision.LastShown("p1", lastFriday9pm), now, myt))
        // Shown last Saturday 00:30 MYT: 6 calendar days, not yet.
        val lastSaturday0030 = now - 6 * day - 9 * hour - 30 * 60_000L
        assertFalse(PromoDecision.shouldShow(freq("weekly"), null, PromoDecision.LastShown("p1", lastSaturday0030), now, myt))
    }

    @Test
    fun frequency_isCaseInsensitive_andUnknownFallsBackToLegacy() {
        assertFalse(PromoDecision.shouldShow(freq("ONCE"), null, PromoDecision.LastShown("p1", now), now, myt))
        // unknown value -> legacy rule (repeat=false): hidden only once dismissed
        assertTrue(PromoDecision.shouldShow(freq("monthly"), null, PromoDecision.LastShown("p1", now), now, myt))
        assertFalse(PromoDecision.shouldShow(freq("monthly"), "p1", null, now, myt))
    }

    @Test
    fun frequency_stillRespectsInactiveAndBlankId() {
        assertFalse(PromoDecision.shouldShow(freq("every").copy(active = false), null, null, now, myt))
        assertFalse(PromoDecision.shouldShow(freq("every", id = " "), null, null, now, myt))
    }

    @Test
    fun recheckOnForeground_firstTime_thenEveryThirtyMinutes_neverOverAnOpenPopup() {
        val t0 = 1_000_000_000L
        assertTrue(PromoDecision.shouldRecheckOnForeground(0L, t0, popupShowing = false))
        assertFalse(PromoDecision.shouldRecheckOnForeground(t0, t0 + 29 * 60_000L, popupShowing = false))
        assertTrue(PromoDecision.shouldRecheckOnForeground(t0, t0 + 30 * 60_000L, popupShowing = false))
        assertFalse(PromoDecision.shouldRecheckOnForeground(0L, t0, popupShowing = true))
        assertFalse(PromoDecision.shouldRecheckOnForeground(t0, t0 + 5 * 3_600_000L, popupShowing = true))
    }

    @Test
    fun eventUrlEncodesParams() {
        assertEquals(
            "https://api.tim3.org/ev?id=abc&promo=p%202&type=seen",
            PromoDecision.eventUrl("https://api.tim3.org/ev", "abc", "p 2", PromoDecision.TYPE_SEEN)
        )
    }
}
