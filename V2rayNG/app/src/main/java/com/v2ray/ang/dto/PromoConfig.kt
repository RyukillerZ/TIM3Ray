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
)
