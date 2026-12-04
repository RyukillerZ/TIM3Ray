package com.v2ray.ang.ui.main

import kotlin.math.pow

/**
 * TIM3Ray: pure formatting rules for the promo popup (no Compose, no Android), so they are
 * unit-tested. The dialog turns these results into styled text and colours.
 */
object PromoFormat {

    /** Upper bound for the close countdown, so a typo like 300 cannot lock users in for minutes. */
    const val MAX_SKIP_SECONDS = 30

    fun skipSeconds(raw: Int): Int = raw.coerceIn(0, MAX_SKIP_SECONDS)

    /** "#RRGGBB" or "#AARRGGBB" (the "#" is optional) as ARGB; null for anything else. */
    fun parseColor(hex: String?): Long? {
        val h = hex?.trim()?.removePrefix("#") ?: return null
        if (h.length != 6 && h.length != 8) return null
        val value = h.toLongOrNull(16) ?: return null
        return if (h.length == 6) 0xFF000000L or value else value
    }

    /** True when white text has more contrast than black on [argb] (WCAG relative luminance). */
    fun prefersLightText(argb: Long): Boolean {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        val luminance = 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        val contrastWithWhite = 1.05 / (luminance + 0.05)
        val contrastWithBlack = (luminance + 0.05) / 0.05
        return contrastWithWhite >= contrastWithBlack
    }

    data class Span(val text: String, val bold: Boolean)

    private val paragraphBreak = Regex("\n[ \t]*(\n[ \t]*)+")

    /**
     * Splits [text] into paragraphs at blank lines; a single newline stays a line break inside its
     * paragraph. Each paragraph is a list of spans, where text between a pair of ** is bold.
     */
    fun paragraphs(text: String?): List<List<Span>> {
        if (text.isNullOrBlank()) return emptyList()
        return text.replace("\r\n", "\n")
            .split(paragraphBreak)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { spans(it) }
    }

    /** Text between pairs of ** becomes bold; an unpaired trailing ** is kept as literal text. */
    fun spans(paragraph: String): List<Span> {
        val parts = paragraph.split("**").toMutableList()
        if (parts.size % 2 == 0) {
            // Even number of parts = one unpaired marker: glue the last part back on literally.
            val last = parts.removeAt(parts.size - 1)
            parts[parts.size - 1] = parts[parts.size - 1] + "**" + last
        }
        return parts.mapIndexedNotNull { index, part ->
            if (part.isEmpty()) null else Span(part, bold = index % 2 == 1)
        }
    }
}
