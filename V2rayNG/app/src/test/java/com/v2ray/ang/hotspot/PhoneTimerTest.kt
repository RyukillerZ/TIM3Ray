package com.v2ray.ang.hotspot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PhoneTimerTest {
    @TempDir
    lateinit var folder: File
    private var phone: Boolean? = true
    private var isRefused = false
    private val writes = mutableListOf<Boolean>()
    private val marker get() = File(folder, "timer")

    /** A new one each time, as each helper process has. */
    private fun timer() = PhoneTimer(marker, { phone }) { if (!isRefused) { phone = it; writes += it }; !isRefused }

    @Test
    fun asWantedAlready_touchesNothing() {
        assertTrue(timer().set(true))
        timer().restore()
        assertEquals(emptyList<Boolean>(), writes)
        assertFalse(marker.exists())
    }

    @Test
    fun changed_andGivenBack() {
        for (own in listOf(true, false)) {
            phone = own
            assertTrue(timer().set(!own))
            assertEquals(!own, phone)
            timer().restore()
            assertEquals(own, phone)
            assertFalse(marker.exists())
        }
    }

    @Test
    fun killedHelper_theNextOneStillKnowsTheUsersSetting() {
        timer().set(false)
        timer().set(false) // the next hotspot, without a restore in between
        timer().restore()
        assertEquals(true, phone)
    }

    @Test
    fun choiceChangedBackAndForth_keepsTheUsersSetting() {
        phone = false
        timer().run { set(true); set(false); set(true); restore() }
        assertEquals(false, phone)
    }

    @Test
    fun refusedOrUnreadable_saysSo_andLeavesNoNote() {
        isRefused = true
        assertFalse(timer().set(false))
        assertFalse(marker.exists())
        phone = null
        assertFalse(timer().set(false))
        timer().restore()
        assertEquals(emptyList<Boolean>(), writes)
    }
}
