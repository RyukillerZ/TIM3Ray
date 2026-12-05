package com.v2ray.ang.handler

import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Pure helpers for the anonymous phone counter, so the decisions are unit-tested without
 * WorkManager, Android or the network. No personal data is involved: only a one-way hash.
 */
object StatsPing {

    /**
     * Android's documented bad value: some old devices all report this same ANDROID_ID, so it
     * cannot tell phones apart and is treated like "no id".
     */
    private const val KNOWN_BAD_ANDROID_ID = "9774d56d682e549c"

    /** Mixed into the hash so the sent id cannot be matched against the raw ANDROID_ID. */
    private const val SALT = "tim3ray-phone-v1:"

    /** The UTC day number for a wall-clock time in millis (one ping is allowed per day). */
    fun epochDay(millis: Long): Long = millis / 86_400_000L

    /** True when today differs from the last day a ping succeeded. */
    fun shouldPing(lastPingDay: Long, todayDay: Long): Boolean = todayDay != lastPingDay

    /**
     * Whether the connect-time ping should be queued: this phone has not been counted today, or an
     * older random id still has to be merged. Otherwise connecting costs no network request.
     */
    fun shouldPingOnConnect(lastPingDay: Long, todayDay: Long, migrating: Boolean): Boolean =
        migrating || shouldPing(lastPingDay, todayDay)

    /**
     * The per-phone id: a salted SHA-256 of ANDROID_ID, cut to 32 hex characters. ANDROID_ID stays
     * the same across uninstall/reinstall for the same signing key and changes only on a factory
     * reset, so one phone is counted once. Returns null when the phone has no usable ANDROID_ID.
     */
    fun deviceIdFrom(androidId: String?): String? {
        val raw = androidId?.trim()?.lowercase()
        if (raw.isNullOrEmpty() || raw == KNOWN_BAD_ANDROID_ID || raw.all { it == '0' }) return null
        val digest = MessageDigest.getInstance("SHA-256").digest((SALT + raw).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** True for an x86 primary ABI: the CI test emulators (phones of TIM3Ray users are ARM). */
    fun isEmulatorAbi(primaryAbi: String?): Boolean = primaryAbi?.startsWith("x86") == true

    /**
     * `base?id=<id>&v=<version>&abi=<abi>[&prev=<old id>]`, each value URL-encoded (JVM-pure).
     * [prev] is the old random per-install id, sent until the server has merged it into [id].
     */
    fun buildUrl(base: String, id: String, version: String, abi: String, prev: String? = null): String {
        val tail = if (!prev.isNullOrBlank() && prev != id) "&prev=${enc(prev)}" else ""
        return "$base?id=${enc(id)}&v=${enc(version)}&abi=${enc(abi)}$tail"
    }

    private fun enc(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")
}
