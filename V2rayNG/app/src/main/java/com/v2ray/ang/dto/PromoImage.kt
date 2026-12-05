package com.v2ray.ang.dto

import java.io.File

/**
 * TIM3Ray: a promo picture or GIF already downloaded (through the tunnel) into the app cache
 * before the popup opens, so the popup appears with the picture in place instead of the text first
 * and the picture later. The image loader reads it from [file], so a large GIF is not held in memory.
 * [width] and [height] are the image's own size, used to reserve its exact space up front.
 */
class PromoImage(val file: File, val width: Int, val height: Int) {
    /** width / height, or null when the size is unknown. */
    val aspectRatio: Float? get() = if (width > 0 && height > 0) width.toFloat() / height else null
}
