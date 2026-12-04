package com.v2ray.ang.handler

import com.v2ray.ang.dto.PromoConfig
import java.net.URLEncoder

/**
 * Pure rules for the in-app promo, unit-tested without the network or Compose.
 */
object PromoDecision {

    /**
     * Show a promo only when it exists, is active, has a non-blank id, and the user has not
     * already dismissed that same id. A new id (new promo) shows again even after an old dismiss.
     */
    fun shouldShow(promo: PromoConfig?, dismissedId: String?): Boolean {
        if (promo == null || !promo.active) return false
        val id = promo.id
        if (id.isNullOrBlank()) return false
        // repeat=true shows on every app open, ignoring the earlier dismissal of this same id.
        if (promo.repeat) return true
        return id != dismissedId
    }

    /** `base?id=<install>&promo=<promoId>&type=<seen|close>`, each value URL-encoded. */
    fun eventUrl(base: String, installId: String, promoId: String, type: String): String =
        "$base?id=${enc(installId)}&promo=${enc(promoId)}&type=${enc(type)}"

    const val TYPE_SEEN = "seen"
    const val TYPE_CLOSE = "close"
    const val TYPE_CLICK = "click"

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
}
