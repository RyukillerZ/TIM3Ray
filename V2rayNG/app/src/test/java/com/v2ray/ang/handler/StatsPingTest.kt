package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StatsPingTest {

    @Test
    fun epochDayIsUtcDayNumber() {
        assertEquals(0L, StatsPing.epochDay(0L))
        assertEquals(0L, StatsPing.epochDay(86_399_999L))
        assertEquals(1L, StatsPing.epochDay(86_400_000L))
        assertEquals(20_000L, StatsPing.epochDay(20_000L * 86_400_000L + 123L))
    }

    @Test
    fun shouldPingOnlyWhenTheDayChanged() {
        assertTrue(StatsPing.shouldPing(lastPingDay = -1L, todayDay = 20_000L))
        assertTrue(StatsPing.shouldPing(lastPingDay = 19_999L, todayDay = 20_000L))
        assertFalse(StatsPing.shouldPing(lastPingDay = 20_000L, todayDay = 20_000L))
    }

    @Test
    fun buildUrlAppendsEncodedQuery() {
        val url = StatsPing.buildUrl("https://api.tim3.org/hit", "a3f9c0", "1.0.1", "arm64-v8a")
        assertEquals("https://api.tim3.org/hit?id=a3f9c0&v=1.0.1&abi=arm64-v8a", url)
    }

    @Test
    fun buildUrlEncodesUnsafeCharacters() {
        val url = StatsPing.buildUrl("https://x/h", "a b", "1.0", "x86_64")
        assertEquals("https://x/h?id=a%20b&v=1.0&abi=x86_64", url)
    }
}
