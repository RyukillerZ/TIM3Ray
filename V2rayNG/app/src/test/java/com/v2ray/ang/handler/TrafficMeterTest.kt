package com.v2ray.ang.handler

import com.v2ray.ang.handler.TrafficMeter.Sample
import com.v2ray.ang.handler.TrafficMeter.Speed
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class TrafficMeterTest {

    @Test
    fun speed_isPerSecond_andTotalsAddUp() {
        val m = TrafficMeter()
        val first = m.add(Sample(proxyUp = 3_000, proxyDown = 30_000), 3_000)
        assertEquals(Speed(up = 1_000, down = 10_000), first.vpn)
        assertNull(first.direct)
        assertFalse(first.quiet)
        m.add(Sample(proxyUp = 1_000, proxyDown = 2_000), 3_000)
        assertEquals(4_000L, m.totalUp)
        assertEquals(32_000L, m.totalDown)
    }

    @Test
    fun directTraffic_isShownOnlyWhenThereIsSome_andNotCountedAsVpn() {
        val m = TrafficMeter()
        val r = m.add(Sample(directUp = 600, directDown = 6_000), 3_000)
        assertEquals(Speed(200, 2_000), r.direct)
        assertEquals(Speed(0, 0), r.vpn)
        assertFalse(r.quiet)
        assertFalse(m.hasTotals)
    }

    @Test
    fun afterAScreenOffGap_noSpeedIsClaimed_butTheBytesCount() {
        val m = TrafficMeter()
        val r = m.add(Sample(proxyDown = 50_000_000), 600_000)
        assertNull(r.vpn)
        assertNull(r.direct)
        assertEquals(50_000_000L, m.totalDown)
    }

    @Test
    fun zeroOrNegativeTime_doesNotDivideByZero() {
        val m = TrafficMeter()
        assertNull(m.add(Sample(proxyDown = 5), 0).vpn)
        assertNull(m.add(Sample(proxyDown = 5), -1).vpn)
    }

    @Test
    fun polling_slowsDownWhenQuiet_andIsBackAtOnceWithTraffic() {
        val m = TrafficMeter()
        repeat(TrafficMeter.QUIET_ROUNDS - 1) { m.add(Sample(), 3_000) }
        assertEquals(TrafficMeter.INTERVAL_MS, m.nextDelayMs())
        assertTrue(m.add(Sample(), 3_000).quiet)
        assertEquals(TrafficMeter.QUIET_INTERVAL_MS, m.nextDelayMs())
        // the slower pace must still give a speed, not look like a screen-off gap
        assertEquals(Speed(0, 1_000), m.add(Sample(proxyDown = 6_000), TrafficMeter.QUIET_INTERVAL_MS).vpn)
        assertEquals(TrafficMeter.INTERVAL_MS, m.nextDelayMs())
    }

    @Test
    fun bytesBeforeACoreReload_areKept_andANewSessionStartsAtZero() {
        val m = TrafficMeter()
        m.absorb(Sample(proxyUp = 10, proxyDown = 20))
        m.add(Sample(proxyUp = 1, proxyDown = 2), 3_000)
        assertEquals(11L, m.totalUp)
        assertEquals(22L, m.totalDown)
        m.reset()
        assertFalse(m.hasTotals)
    }

    @Test
    fun sizes_areShort() {
        fun s(v: Long) = TrafficMeter.size(v, Locale.US)
        assertEquals("0 B", s(0))
        assertEquals("0 B", s(-5))
        assertEquals("999 B", s(999))
        assertEquals("1.0 KB", s(1_000))
        assertEquals("45 KB", s(45 * 1024))
        assertEquals("1.2 MB", s((1.2 * 1024 * 1024).toLong()))
        assertEquals("230 MB", s(230L * 1024 * 1024))
        assertEquals("1.0 GB", s(1000L * 1024 * 1024))
        // never "10.0": one decimal only below 10
        assertEquals("10 MB", s((9.97 * 1024 * 1024).toLong()))
    }

    @Test
    fun lines_readTheSameWay() {
        assertEquals("↓ 1.2 MB/s · ↑ 45 KB/s", TrafficMeter.speedLine(Speed(45 * 1024, (1.2 * 1024 * 1024).toLong()), Locale.US))
        assertEquals("↓ 230 MB · ↑ 12 MB", TrafficMeter.totalLine(230L shl 20, 12L shl 20, Locale.US))
    }
}
