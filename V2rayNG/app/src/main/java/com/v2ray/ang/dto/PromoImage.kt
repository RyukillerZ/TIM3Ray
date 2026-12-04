package com.v2ray.ang.dto

/**
 * TIM3Ray: a promo picture or GIF already downloaded (through the tunnel) before the popup opens,
 * so the popup appears with the picture in place instead of the text first and the picture later.
 * [width] and [height] are the image's own size, used to reserve its exact space up front.
 */
class PromoImage(val bytes: ByteArray, val width: Int, val height: Int) {
    /** width / height, or null when the size is unknown. */
    val aspectRatio: Float? get() = if (width > 0 && height > 0) width.toFloat() / height else null
}
