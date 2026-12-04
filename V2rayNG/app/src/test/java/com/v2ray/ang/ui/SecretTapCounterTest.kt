package com.v2ray.ang.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SecretTapCounterTest {

    private fun tapTimes(counter: SecretTapCounter, times: List<Long>): List<Boolean> =
        times.map { counter.onTap(it) }

    @Test
    fun sevenQuickTaps_triggerOnTheSeventh() {
        val results = tapTimes(SecretTapCounter(), (0L..6L).map { it * 200 })
        assertTrue(results.dropLast(1).none { it })
        assertTrue(results.last())
    }

    @Test
    fun sixTaps_doNotTrigger() {
        val results = tapTimes(SecretTapCounter(), (0L..5L).map { it * 200 })
        assertTrue(results.none { it })
    }

    @Test
    fun slowTaps_startOver() {
        val counter = SecretTapCounter()
        // Six quick taps, then a pause past the window: the count restarts.
        tapTimes(counter, (0L..5L).map { it * 200 })
        assertFalse(counter.onTap(10_000L))
        // Five more quick taps after the restart reach seven only with the restart tap counted.
        val more = tapTimes(counter, (1L..6L).map { 10_000L + it * 200 })
        assertTrue(more.dropLast(1).none { it })
        assertTrue(more.last())
    }

    @Test
    fun countResets_afterTriggering() {
        val counter = SecretTapCounter()
        tapTimes(counter, (0L..6L).map { it * 100 })
        val again = tapTimes(counter, (7L..12L).map { it * 100 })
        assertTrue(again.none { it })
    }
}
