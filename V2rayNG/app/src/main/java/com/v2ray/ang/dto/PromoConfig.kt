package com.v2ray.ang.dto

import com.google.gson.annotations.SerializedName

/**
 * One in-app promo, as served by promo.json from the owner's Cloudflare Worker. When [active] is
 * false, or the file is absent/unparseable, no promo is shown. Only the owner's own content.
 */
data class PromoConfig(
    @SerializedName("id") val id: String? = null,
    @SerializedName("active") val active: Boolean = false,
    @SerializedName("title") val title: String? = null,
    @SerializedName("text") val text: String? = null,
    @SerializedName("image") val image: String? = null,
    @SerializedName("button_text") val buttonText: String? = null,
    @SerializedName("button_url") val buttonUrl: String? = null,
    @SerializedName("dismissible") val dismissible: Boolean = true,
    /** true = show every app open; false/absent = show once per id (until dismissed). */
    @SerializedName("repeat") val repeat: Boolean = false,
    /** Seconds before the close button unlocks (countdown); 0/absent = close at once. Capped. */
    @SerializedName("skip_after") val skipAfter: Int = 0,
    /** Link button colour, "#RRGGBB" or "#AARRGGBB"; absent/invalid = the app's theme colour. */
    @SerializedName("button_color") val buttonColor: String? = null,
    /** "start" = left-aligned text; absent/anything else = centred. */
    @SerializedName("text_align") val textAlign: String? = null,
    /** "every" | "once" | "daily" | "weekly"; absent = the older [repeat] rule. See PromoDecision. */
    @SerializedName("frequency") val frequency: String? = null,
    /** For frequency "every": minutes to wait after this phone last showed it; absent/0 = none. */
    @SerializedName("gap_minutes") val gapMinutes: Int? = null,
)
