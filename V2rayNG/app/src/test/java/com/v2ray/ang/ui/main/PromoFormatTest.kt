package com.v2ray.ang.ui.main

import com.v2ray.ang.ui.main.PromoFormat.Span
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PromoFormatTest {

    @Test
    fun skipSeconds_isClampedToZeroAndMax() {
        assertEquals(0, PromoFormat.skipSeconds(0))
        assertEquals(0, PromoFormat.skipSeconds(-5))
        assertEquals(5, PromoFormat.skipSeconds(5))
        assertEquals(PromoFormat.MAX_SKIP_SECONDS, PromoFormat.skipSeconds(300))
    }

    @Test
    fun parseColor_acceptsRgbAndArgb_rejectsJunk() {
        assertEquals(0xFFE50914L, PromoFormat.parseColor("#E50914"))
        assertEquals(0xFFE50914L, PromoFormat.parseColor("e50914"))
        assertEquals(0x80112233L, PromoFormat.parseColor("#80112233"))
        assertNull(PromoFormat.parseColor(null))
        assertNull(PromoFormat.parseColor(""))
        assertNull(PromoFormat.parseColor("#FFF"))
        assertNull(PromoFormat.parseColor("#GG0000"))
        assertNull(PromoFormat.parseColor("red"))
    }

    @Test
    fun prefersLightText_onDarkColours_darkTextOnLight() {
        assertTrue(PromoFormat.prefersLightText(0xFFE50914L))  // OTT red
        assertTrue(PromoFormat.prefersLightText(0xFF000000L))
        assertFalse(PromoFormat.prefersLightText(0xFFFFFFFFL))
        assertFalse(PromoFormat.prefersLightText(0xFFFFD600L))  // yellow
    }

    @Test
    fun paragraphs_splitOnBlankLines_keepSingleNewlines() {
        val result = PromoFormat.paragraphs("Line one\nline two\n\n  \nSecond 🎉\r\n\r\nThird")
        assertEquals(
            listOf(
                listOf(Span("Line one\nline two", false)),
                listOf(Span("Second 🎉", false)),
                listOf(Span("Third", false)),
            ),
            result
        )
    }

    @Test
    fun paragraphs_emptyOrBlank_isEmpty() {
        assertTrue(PromoFormat.paragraphs(null).isEmpty())
        assertTrue(PromoFormat.paragraphs("  \n\n ").isEmpty())
    }

    @Test
    fun spans_markBoldBetweenPairs() {
        assertEquals(
            listOf(Span("Pakej ", false), Span("RM10", true), Span(" sebulan", false)),
            PromoFormat.spans("Pakej **RM10** sebulan")
        )
        assertEquals(listOf(Span("All bold", true)), PromoFormat.spans("**All bold**"))
    }

    @Test
    fun spans_unpairedMarker_staysLiteral() {
        assertEquals(
            listOf(Span("a ", false), Span("b", true), Span(" c ** d", false)),
            PromoFormat.spans("a **b** c ** d")
        )
        assertEquals(listOf(Span("only ** one", false)), PromoFormat.spans("only ** one"))
    }
}
