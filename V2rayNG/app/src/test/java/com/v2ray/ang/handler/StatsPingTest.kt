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
    fun connectPing_onlyWhenNotCountedToday_orStillMigrating() {
        // Fresh install (never pinged) or a new day: queue it.
        assertTrue(StatsPing.shouldPingOnConnect(lastPingDay = -1L, todayDay = 20_000L, migrating = false))
        assertTrue(StatsPing.shouldPingOnConnect(lastPingDay = 19_999L, todayDay = 20_000L, migrating = false))
        // Already counted today: every further connect costs nothing.
        assertFalse(StatsPing.shouldPingOnConnect(lastPingDay = 20_000L, todayDay = 20_000L, migrating = false))
        // An old random id still to merge: send even if counted today.
        assertTrue(StatsPing.shouldPingOnConnect(lastPingDay = 20_000L, todayDay = 20_000L, migrating = true))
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
    fun buildUrlAddsPrevOnlyWhenItDiffers() {
        assertEquals(
            "https://x/h?id=new1&v=1.0.0&abi=arm64-v8a&prev=old1",
            StatsPing.buildUrl("https://x/h", "new1", "1.0.0", "arm64-v8a", prev = "old1")
        )
        assertEquals("https://x/h?id=new1&v=1.0.0&abi=arm64-v8a", StatsPing.buildUrl("https://x/h", "new1", "1.0.0", "arm64-v8a", prev = "new1"))
        assertEquals("https://x/h?id=new1&v=1.0.0&abi=arm64-v8a", StatsPing.buildUrl("https://x/h", "new1", "1.0.0", "arm64-v8a", prev = " "))
    }

    @Test
    fun deviceIdIsStableHexAndCaseInsensitive() {
        val a = StatsPing.deviceIdFrom("3F2504E04F891001")
        val b = StatsPing.deviceIdFrom(" 3f2504e04f891001 ")
        assertEquals(a, b)
        assertEquals(32, a!!.length)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
        // the raw ANDROID_ID never appears in the id that is sent
        assertFalse(a.contains("3f2504e04f891001"))
    }

    @Test
    fun deviceIdDiffersPerPhone() {
        assertTrue(StatsPing.deviceIdFrom("1111222233334444") != StatsPing.deviceIdFrom("1111222233334445"))
    }

    @Test
    fun deviceIdRejectsMissingAndKnownBadValues() {
        assertEquals(null, StatsPing.deviceIdFrom(null))
        assertEquals(null, StatsPing.deviceIdFrom(""))
        assertEquals(null, StatsPing.deviceIdFrom("9774d56d682e549c"))
        assertEquals(null, StatsPing.deviceIdFrom("0000000000000000"))
    }

    @Test
    fun emulatorAbiIsX86Only() {
        assertTrue(StatsPing.isEmulatorAbi("x86_64"))
        assertTrue(StatsPing.isEmulatorAbi("x86"))
        assertFalse(StatsPing.isEmulatorAbi("arm64-v8a"))
        assertFalse(StatsPing.isEmulatorAbi("armeabi-v7a"))
        assertFalse(StatsPing.isEmulatorAbi(null))
    }

    @Test
    fun buildUrlEncodesUnsafeCharacters() {
        val url = StatsPing.buildUrl("https://x/h", "a b", "1.0", "x86_64")
        assertEquals("https://x/h?id=a%20b&v=1.0&abi=x86_64", url)
    }
}
