package com.v2ray.ang.hotspot

import java.net.Inet4Address
import java.net.InetAddress

/** The decisions of a sharing session, without Android. Networks are their handles. */
object TetherPolicy {

    /** With no device for this long the hotspot turns itself off. */
    const val IDLE_LIMIT_MS = 10 * 60_000L

    /** Used when the outgoing network names no IPv4 DNS server. */
    val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")

    private const val MAX_NETWORK_DNS = 2

    /** @param upstream where Android sends the hotspot's traffic; null when nowhere. */
    data class Observation(
        val isHotspotOn: Boolean,
        val own: Long,
        val upstream: Long?,
        val hasOutgoing: Boolean,
    )

    sealed interface Verdict {
        data class Keep(val phase: TetherPhase) : Verdict

        /** Fine if it passes soon; a failure if it stays. */
        data object UpstreamMissing : Verdict
        data class End(val reason: TetherEnd) : Verdict
    }

    fun judge(now: Observation): Verdict = when {
        !now.isHotspotOn -> Verdict.End(TetherEnd.HOTSPOT_OFF)
        now.upstream == null -> Verdict.UpstreamMissing
        // The devices would leave past the VPN, or past what the user chose: never keep that up.
        now.upstream != now.own -> Verdict.End(TetherEnd.BYPASSED)
        else -> Verdict.Keep(if (now.hasOutgoing) TetherPhase.ON else TetherPhase.WAITING)
    }

    /**
     * At the idle limit: end only if nothing was carried either, in case this phone does not report
     * its hotspot devices.
     */
    fun isIdle(clients: Int, carriedBefore: Long, carriedNow: Long): Boolean =
        clients == 0 && carriedNow == carriedBefore

    /**
     * Whether Android reports our network before every network tethering could take instead.
     * @param order networks as reported; true for those rivals. An order without ours proves nothing.
     */
    fun <N> isSeenInTime(order: List<Pair<N, Boolean>>, own: N?): Boolean {
        val ours = order.indexOfFirst { it.first == own }
        val firstRival = order.indexOfFirst { it.second }
        return ours >= 0 && (firstRival < 0 || ours < firstRival)
    }

    /**
     * DNS servers handed to the hotspot: the outgoing network's own, so ad blocking and the VPN's
     * DNS apply to the devices too, then a public one. IPv4 only, as the hotspot is.
     */
    fun dnsServers(ofNetwork: List<InetAddress>): List<InetAddress> {
        val own = ofNetwork.filter { it is Inet4Address && !it.isLoopbackAddress && !it.isAnyLocalAddress }
            .take(MAX_NETWORK_DNS)
        val fallback = FALLBACK_DNS.map { InetAddress.getByName(it) }
        return if (own.isEmpty()) fallback else (own + fallback.first()).distinct()
    }
}
