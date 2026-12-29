package com.v2ray.ang.handler

import java.util.Locale

/**
 * TIM3Ray: turns the core's traffic counters into what the VPN notification shows.
 * Pure (no Android), so the numbers, the wording rules and the polling pace are JVM-tested.
 * Not thread-safe; [NotificationManager] guards it.
 */
class TrafficMeter {

    /** Bytes counted since the previous query. */
    data class Sample(
        val proxyUp: Long = 0,
        val proxyDown: Long = 0,
        val directUp: Long = 0,
        val directDown: Long = 0,
    ) {
        val proxy: Long get() = proxyUp + proxyDown
        val direct: Long get() = directUp + directDown
        val isZero: Boolean get() = proxy + direct == 0L
    }

    /** Bytes per second. */
    data class Speed(val up: Long, val down: Long)

    data class Reading(
        /** Null when the time since the previous query was too long for a "speed now" (screen was off). */
        val vpn: Speed?,
        /** Traffic that went around the VPN (Direct rules); null when there was none. */
        val direct: Speed?,
        val quiet: Boolean,
    )

    /** VPN bytes of this session. */
    var totalUp = 0L
        private set
    var totalDown = 0L
        private set

    private var quietRounds = 0

    val hasTotals: Boolean get() = totalUp + totalDown > 0

    fun reset() {
        totalUp = 0
        totalDown = 0
        quietRounds = 0
    }

    /** Counts [sample] into the session totals only (before the core's counters are lost). */
    fun absorb(sample: Sample) {
        totalUp += sample.proxyUp
        totalDown += sample.proxyDown
    }

    fun add(sample: Sample, elapsedMs: Long): Reading {
        absorb(sample)
        quietRounds = if (sample.isZero) quietRounds + 1 else 0
        if (elapsedMs <= 0 || elapsedMs > MAX_SPEED_WINDOW_MS) return Reading(null, null, quiet = false)
        return Reading(
            vpn = Speed(perSecond(sample.proxyUp, elapsedMs), perSecond(sample.proxyDown, elapsedMs)),
            direct = if (sample.direct == 0L) null
            else Speed(perSecond(sample.directUp, elapsedMs), perSecond(sample.directDown, elapsedMs)),
            quiet = sample.isZero,
        )
    }

    /** The pause before the next query: half as often once nothing has moved for a while. */
    fun nextDelayMs(): Long = if (quietRounds >= QUIET_ROUNDS) QUIET_INTERVAL_MS else INTERVAL_MS

    companion object {
        const val INTERVAL_MS = 3_000L
        const val QUIET_INTERVAL_MS = 6_000L
        const val QUIET_ROUNDS = 5

        /** Longer than this and the average says nothing about the speed now. */
        const val MAX_SPEED_WINDOW_MS = 10_000L

        private fun perSecond(bytes: Long, elapsedMs: Long): Long = bytes * 1000 / elapsedMs

        /** "0 B", "45 KB", "1.2 MB", "230 MB": one decimal below 10, none above, so the line stays short. */
        fun size(bytes: Long, locale: Locale = Locale.getDefault()): String {
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var value = bytes.coerceAtLeast(0).toDouble()
            var unit = 0
            // 999.5 and up would print as "1000", so it moves to the next unit.
            while (value >= 999.5 && unit < units.size - 1) {
                value /= 1024
                unit++
            }
            val format = if (unit == 0 || value >= 9.95) "%.0f %s" else "%.1f %s"
            return String.format(locale, format, value, units[unit])
        }

        // Android collapses repeated spaces in a notification, so a dot separates the two.
        /** "↓ 1.2 MB/s · ↑ 45 KB/s" */
        fun speedLine(speed: Speed, locale: Locale = Locale.getDefault()): String =
            "↓ ${size(speed.down, locale)}/s · ↑ ${size(speed.up, locale)}/s"

        /** "↓ 230 MB · ↑ 12 MB" */
        fun totalLine(down: Long, up: Long, locale: Locale = Locale.getDefault()): String =
            "↓ ${size(down, locale)} · ↑ ${size(up, locale)}"
    }
}
