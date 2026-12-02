package com.v2ray.ang.handler

import com.v2ray.ang.dto.PromoConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromoDecisionTest {

    private fun promo(id: String? = "p1", active: Boolean = true) =
        PromoConfig(id = id, active = active, title = "x", text = "y")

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
    fun eventUrlEncodesParams() {
        assertEquals(
            "https://api.tim3.org/ev?id=abc&promo=p%202&type=seen",
            PromoDecision.eventUrl("https://api.tim3.org/ev", "abc", "p 2", PromoDecision.TYPE_SEEN)
        )
    }
}
