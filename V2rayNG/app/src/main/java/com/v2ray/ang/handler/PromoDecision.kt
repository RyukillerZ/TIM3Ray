package com.v2ray.ang.handler

import com.v2ray.ang.dto.PromoConfig
import java.net.URLEncoder

/**
 * Pure rules for the in-app promo, unit-tested without the network or Compose.
 */
object PromoDecision {

    const val FREQ_EVERY = "every"
    const val FREQ_ONCE = "once"
    const val FREQ_DAILY = "daily"
    const val FREQ_WEEKLY = "weekly"

    private const val DAY_MS = 86_400_000L

    /** Upper bound for "gap_minutes" (7 days), so a wrong value cannot silence a promo for ever. */
    const val MAX_GAP_MINUTES = 7 * 24 * 60

    /** When this phone last showed a promo, and which one. */
    data class LastShown(val id: String, val atMillis: Long)

    /**
     * Show a promo only when it exists, is active and has a non-blank id. Then:
     * - frequency "every": on every connect (one per connect, enforced by the caller), but not
     *   again until "gap_minutes" have passed since this phone last showed that id (absent/0 = no
     *   gap; a clock set back counts as passed, so the promo is never stuck);
     * - "once": never again after this phone has shown that id;
     * - "daily": again on a new local calendar day;
     * - "weekly": again on the 7th local calendar day after it was last shown (same weekday);
     * - no/unknown frequency (older promo.json): repeat=true shows every time, otherwise until
     *   the user dismisses that id.
     * A different id (a new promo) always counts as not shown yet.
     *
     * @param zoneOffsetMillis the phone's UTC offset at [nowMillis], so "daily" follows local midnight.
     */
    fun shouldShow(
        promo: PromoConfig?,
        dismissedId: String?,
        lastShown: LastShown? = null,
        nowMillis: Long = 0L,
        zoneOffsetMillis: Long = 0L,
    ): Boolean {
        if (promo == null || !promo.active) return false
        val id = promo.id
        if (id.isNullOrBlank()) return false
        val shownBefore = lastShown?.takeIf { it.id == id }
        return when (promo.frequency?.trim()?.lowercase()) {
            FREQ_EVERY -> shownBefore == null ||
                (nowMillis - shownBefore.atMillis).let { it < 0 || it >= gapMillis(promo) }
            FREQ_ONCE -> shownBefore == null
            FREQ_DAILY -> shownBefore == null ||
                localDay(shownBefore.atMillis, zoneOffsetMillis) != localDay(nowMillis, zoneOffsetMillis)
            // Calendar days, not 7 x 24 h: otherwise an open at 8pm a week after a 9pm showing is
            // refused, and with a single-weekday schedule that whole week is missed.
            FREQ_WEEKLY -> shownBefore == null ||
                localDay(nowMillis, zoneOffsetMillis) - localDay(shownBefore.atMillis, zoneOffsetMillis) >= 7
            // Legacy promo.json without "frequency".
            else -> promo.repeat || id != dismissedId
        }
    }

    /** Shortest gap between two promo checks when the app keeps coming back to the screen. */
    const val RECHECK_MS = 30 * 60_000L

    /**
     * Whether to check for a promo again when the app comes back to the screen (e.g. reopened from
     * recents while the VPN kept running, which neither re-creates the screen nor reconnects).
     * Never while a popup is open, and at most once per [RECHECK_MS]; the frequency rules in
     * [shouldShow] still decide whether anything is shown.
     */
    fun shouldRecheckOnForeground(lastCheckAt: Long, nowMillis: Long, popupShowing: Boolean): Boolean =
        !popupShowing && (lastCheckAt <= 0L || nowMillis - lastCheckAt >= RECHECK_MS)

    /** The promo's gap between two showings of frequency "every", in milliseconds (0..7 days). */
    fun gapMillis(promo: PromoConfig): Long =
        (promo.gapMinutes ?: 0).coerceIn(0, MAX_GAP_MINUTES) * 60_000L

    private fun localDay(millis: Long, zoneOffsetMillis: Long): Long =
        Math.floorDiv(millis + zoneOffsetMillis, DAY_MS)

    /** `base?id=<install>&promo=<promoId>&type=<seen|close>`, each value URL-encoded. */
    fun eventUrl(base: String, installId: String, promoId: String, type: String): String =
        "$base?id=${enc(installId)}&promo=${enc(promoId)}&type=${enc(type)}"

    const val TYPE_SEEN = "seen"
    const val TYPE_CLOSE = "close"
    const val TYPE_CLICK = "click"

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
