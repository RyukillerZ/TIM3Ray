package com.v2ray.ang.handler

/**
 * TIM3Ray: when to tell the user the hotspot address changed. Android (11 and later) picks the
 * hotspot subnet itself and may pick another one after a reboot, so devices set up with the old
 * address stop reaching the shared proxy. Pure rules; [HotspotAddressWatcher] feeds them.
 */
object HotspotAddressPolicy {

    enum class Action {
        /** Nothing to do. */
        NONE,

        /** First address seen: remember it quietly (the user is setting up now). */
        REMEMBER,

        /** The address differs from the one devices were set up with: remember it and notify. */
        NOTIFY,
    }

    fun decide(last: String?, current: String?): Action = when {
        current.isNullOrBlank() -> Action.NONE
        last.isNullOrBlank() -> Action.REMEMBER
        current == last -> Action.NONE
        else -> Action.NOTIFY
    }

    /**
     * Tethered interfaces in the order their address is used: Wi-Fi hotspot first, then USB, then
     * Bluetooth, then anything else; the input order breaks ties.
     */
    fun preferred(interfaces: List<String>): List<String> = interfaces.sortedBy { rank(it) }

    private fun rank(name: String): Int = when {
        WIFI.any { name.startsWith(it) } -> 0
        USB.any { name.startsWith(it) } -> 1
        name.startsWith("bt-pan") -> 2
        else -> 3
    }

    private val WIFI = listOf("ap", "swlan", "softap", "wlan")
    private val USB = listOf("rndis", "usb", "ncm")

    /** Later looks for the address after tethering starts, as Android assigns it a moment after. */
    val RETRY_DELAYS_MS = listOf(0L, 2_000L, 5_000L)
}
