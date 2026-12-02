package com.v2ray.ang.handler

import java.net.URLEncoder

/**
 * Pure helpers for the anonymous install counter, so the decisions are unit-tested without
 * WorkManager or the network. No personal data is involved: only a random per-install id.
 */
object StatsPing {

    /** The UTC day number for a wall-clock time in millis (one ping is allowed per day). */
    fun epochDay(millis: Long): Long = millis / 86_400_000L

    /** True when today differs from the last day a ping succeeded. */
    fun shouldPing(lastPingDay: Long, todayDay: Long): Boolean = todayDay != lastPingDay

    /** `base?id=<id>&v=<version>&abi=<abi>`, each value URL-encoded (JVM-pure, no Android Uri). */
    fun buildUrl(base: String, id: String, version: String, abi: String): String =
        "$base?id=${enc(id)}&v=${enc(version)}&abi=${enc(abi)}"

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
