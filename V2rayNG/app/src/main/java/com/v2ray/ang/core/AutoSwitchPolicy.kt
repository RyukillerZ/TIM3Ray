package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import java.security.MessageDigest

/**
 * TIM3Ray auto-switch decisions: which saved configs take part, in what order, and which one to
 * try next when the current one carries no traffic. Free of Android and native types so every
 * decision has a JVM test; CoreServiceManager runs the probes and the reloads.
 *
 * The user's list is stored as config fingerprints, not GUIDs: a subscription update gives every
 * config a new GUID, while a fingerprint (type, server, port and transport, without the name or
 * credentials) survives it, so the list still finds the configs after an update or a renewal.
 *
 * Since 1.0.3 the main config is the one selected on the main screen; the list holds the backups,
 * one or more, tried in the user's order after the main config ([chain]). Lists saved by 1.0.2
 * (which could include the main config) and 1.0.3 (one entry) are read as they are. While a backup
 * runs, the main config is tested outside the tunnel and taken back once it works again
 * ([Recovery]); the other backups are not tested in the background.
 */
object AutoSwitchPolicy {

    /** Probe budgets the user can choose, in seconds. */
    val TIMEOUT_CHOICES_S = intArrayOf(5, 8, 10)
    const val DEFAULT_TIMEOUT_S = 8

    /** An SSH config first has to log in (payload, TLS, [delay_split]); this caps that wait. */
    const val SSH_LOGIN_CAP_MS = 20_000L

    /** A config that just failed is tried last for this long, so two flaky configs do not flap. */
    const val COOLDOWN_MS = 10 * 60_000L

    /**
     * Watchdog failures before switching config. The watchdog reloads the same config at 2
     * ([ReconnectPolicy.FAILURES_BEFORE_RELOAD]); a failure after that reload moves on.
     */
    const val SWITCH_AFTER_FAILURES = ReconnectPolicy.FAILURES_BEFORE_RELOAD + 1

    /** Configs that can take part. SOCKS and HTTP are left out: on a TIM3Ray phone they are the
     *  other phone's hotspot proxy, which only works while joined to that hotspot. Composite and
     *  raw-JSON types have no single server to fingerprint. */
    private val ELIGIBLE = setOf(
        EConfigType.VMESS,
        EConfigType.SHADOWSOCKS,
        EConfigType.VLESS,
        EConfigType.TROJAN,
        EConfigType.WIREGUARD,
        EConfigType.HYSTERIA2,
        EConfigType.HYSTERIA,
        EConfigType.MASQUE,
        EConfigType.SSH,
    )

    fun isEligible(type: EConfigType): Boolean = type in ELIGIBLE

    /** A config in the user's order, resolved to the GUID it has now. */
    data class Entry(val guid: String, val fingerprint: String)

    data class Resolved(
        val entries: List<Entry>,
        /** Fingerprints in the user's list that match no saved config any more. */
        val missing: Int,
    )

    /**
     * Stable identity of a config: type, server, port and transport settings. Leaves out the
     * name (sellers rename configs) and credentials (renewals change them). Null for a type that
     * cannot take part or a config without a server.
     */
    fun fingerprint(p: ProfileItem): String? {
        if (!isEligible(p.configType)) return null
        val server = p.server?.trim()?.lowercase().orEmpty()
        if (server.isEmpty()) return null
        val parts = listOf(
            p.configType.value.toString(),
            server,
            p.serverPort?.trim().orEmpty(),
            p.network.orEmpty(),
            p.headerType.orEmpty(),
            p.host?.trim()?.lowercase().orEmpty(),
            p.path.orEmpty(),
            p.serviceName.orEmpty(),
            p.security.orEmpty(),
            p.sni?.trim()?.lowercase().orEmpty(),
            p.sshProxy?.trim()?.lowercase().orEmpty(),
            p.sshTls.orEmpty(),
            p.sshSni?.trim()?.lowercase().orEmpty(),
            p.sshPayload.orEmpty(),
        )
        val digest = MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    /**
     * The user's [order] (fingerprints) matched against the saved configs in [profiles] (GUID and
     * profile, in list order). The same fingerprint twice takes two different configs.
     */
    fun resolve(order: List<String>, profiles: List<Pair<String, ProfileItem>>): Resolved {
        val byFingerprint = LinkedHashMap<String, MutableList<String>>()
        profiles.forEach { (guid, profile) ->
            fingerprint(profile)?.let { byFingerprint.getOrPut(it) { ArrayList() }.add(guid) }
        }
        val used = HashSet<String>()
        val entries = ArrayList<Entry>()
        var missing = 0
        order.forEach { fp ->
            val guid = byFingerprint[fp]?.firstOrNull { it !in used }
            if (guid == null) {
                missing++
            } else {
                used += guid
                entries += Entry(guid, fp)
            }
        }
        return Resolved(entries, missing)
    }

    /**
     * Whether auto-switch runs for a session that starts on a config of [selectedType] with
     * [selectedFingerprint]: switched on, the config can take part (a hotspot SOCKS/HTTP config
     * chosen by hand turns it off), and the list offers at least one other config.
     */
    fun isActive(enabled: Boolean, selectedType: EConfigType?, selectedFingerprint: String?, order: List<String>): Boolean =
        enabled && selectedType != null && isEligible(selectedType) &&
            order.any { it != selectedFingerprint }

    /**
     * The config to start with: the last one that worked on this network when the selected
     * config is part of the list, otherwise the selected one (a config picked from outside the
     * list is the user's explicit choice). Returns the GUID to select, or null to keep it.
     */
    fun startGuid(selectedFingerprint: String?, order: List<Entry>, lastSuccessFingerprint: String?): String? {
        if (selectedFingerprint == null || order.none { it.fingerprint == selectedFingerprint }) return null
        if (lastSuccessFingerprint == null || lastSuccessFingerprint == selectedFingerprint) return null
        return order.firstOrNull { it.fingerprint == lastSuccessFingerprint }?.guid
    }

    /**
     * The next config to try after [currentFingerprint], in the user's order with wrap-around,
     * skipping the current one and those already [tried] this round. A config still in its
     * [cooldownUntil] time is tried only when nothing else is left. Null when the round is over.
     */
    fun next(
        order: List<Entry>,
        currentFingerprint: String?,
        tried: Set<String>,
        cooldownUntil: Map<String, Long>,
        nowMs: Long,
    ): Entry? {
        if (order.isEmpty()) return null
        val start = order.indexOfFirst { it.fingerprint == currentFingerprint }
        val rotated = (1..order.size).map { order[(start + it).mod(order.size)] }
        val candidates = rotated.filter { it.fingerprint != currentFingerprint && it.fingerprint !in tried }
        return candidates.firstOrNull { (cooldownUntil[it.fingerprint] ?: 0L) <= nowMs } ?: candidates.firstOrNull()
    }

    /** Whether a watchdog failure count means: switch to the next config. */
    fun shouldSwitch(watchdogFailures: Int): Boolean = watchdogFailures >= SWITCH_AFTER_FAILURES

    /** The chosen probe budget in ms, falling back to the default for an unknown value. */
    fun timeoutMs(seconds: Int?): Long =
        (seconds?.takeIf { it in TIMEOUT_CHOICES_S } ?: DEFAULT_TIMEOUT_S) * 1_000L

    /**
     * The configs a session switches between: the main config first, then every backup still
     * matching a saved config ([resolve]) in the user's order, without the main config and
     * without a second entry for the same config. Empty without a main config.
     */
    fun chain(primary: Entry?, order: List<Entry>): List<Entry> {
        if (primary == null) return emptyList()
        val seen = hashSetOf(primary.fingerprint)
        return listOf(primary) + order.filter { seen.add(it.fingerprint) }
    }

    // ── Restarts ───────────────────────────────────────────────────────────────
    // A restart (a setting or hotspot change, the notification's restart) stops and starts the
    // service; it carries on with the config in use and the same main config. A real stop selects
    // the main config again instead.

    /** The main config and the config auto-switch put in use, carried over a restart. */
    data class Carried(val primaryGuid: String, val inUseGuid: String)

    /**
     * At a restart's stop: what to carry over, or null to start afresh (auto-switch did not pick
     * the config in use, or the user selected another config meanwhile).
     */
    fun carryOverRestart(primary: String?, autoSelected: String?, selected: String?): Carried? =
        if (primary != null && autoSelected != null && selected == autoSelected && selected != primary) {
            Carried(primary, autoSelected)
        } else {
            null
        }

    /** At a start: the session's main config, from a restart's [carried] state when it still applies. */
    fun sessionPrimary(carried: Carried?, selected: String?, carriedPrimaryExists: Boolean): String? =
        if (carried != null && carried.inUseGuid == selected && carriedPrimaryExists) carried.primaryGuid else selected

    // ── Going back to the main config ──────────────────────────────────────────
    // Checks ride on the watchdog's healthy probe, which runs every 3 min with the screen on and
    // not at all with it off, so these times are reached at the next probe after them.

    /** First test of the main config after the backup took over. */
    const val RECOVERY_FIRST_CHECK_MS = 3 * 60_000L

    /** Between tests while the main config still fails. */
    const val RECOVERY_INTERVAL_MS = 6 * 60_000L

    /** Between tests once it failed [RECOVERY_SLOW_AFTER_FAILS] times in a row. */
    const val RECOVERY_SLOW_INTERVAL_MS = 15 * 60_000L
    const val RECOVERY_SLOW_AFTER_FAILS = 3

    /** Passed tests in a row before going back; the second is made at the next probe. */
    const val RECOVERY_PASSES = 2

    /** Going back waits for a quiet tunnel at most this long, then goes anyway. */
    const val SWITCH_BACK_DEADLINE_MS = 15 * 60_000L

    /** The main config failing this soon after going back is flapping... */
    const val FLAP_WINDOW_MS = 10 * 60_000L

    /** ...so the backup is kept this long before the main config is tested again. */
    const val FLAP_HOLD_MS = 30 * 60_000L

    /** Quiet tunnel: at most [QUIET_MAX_BYTES] in and out over [QUIET_SAMPLE_MS] (about 4 KB/s). */
    const val QUIET_SAMPLE_MS = 5_000L
    const val QUIET_MAX_BYTES = 20_000L

    data class Recovery(
        /** Tests passed in a row. */
        val passes: Int = 0,
        /** Tests failed in a row. */
        val fails: Int = 0,
        /** Earliest time of the next test. */
        val nextCheckAt: Long,
        /** When enough tests passed; going back waits for a quiet tunnel from then on. */
        val readySince: Long? = null,
    )

    /** The backup took over at [nowMs]; [holdUntil] is a flapping hold still running, or 0. */
    fun startRecovery(nowMs: Long, holdUntil: Long = 0L): Recovery =
        Recovery(nextCheckAt = maxOf(nowMs + RECOVERY_FIRST_CHECK_MS, holdUntil))

    /** Whether to test the main config now. */
    fun recoveryCheckDue(r: Recovery, nowMs: Long): Boolean = r.readySince == null && nowMs >= r.nextCheckAt

    /** The state after one test of the main config. */
    fun afterRecoveryCheck(r: Recovery, passed: Boolean, nowMs: Long): Recovery {
        if (passed) {
            val passes = r.passes + 1
            val ready = passes >= RECOVERY_PASSES
            return Recovery(passes = passes, fails = 0, nextCheckAt = nowMs, readySince = if (ready) nowMs else null)
        }
        val fails = r.fails + 1
        val wait = if (fails >= RECOVERY_SLOW_AFTER_FAILS) RECOVERY_SLOW_INTERVAL_MS else RECOVERY_INTERVAL_MS
        return Recovery(passes = 0, fails = fails, nextCheckAt = nowMs + wait)
    }

    /** Go back now: the main config is confirmed and the tunnel is quiet, or waiting took too long. */
    fun shouldSwitchBack(r: Recovery, tunnelQuiet: Boolean, nowMs: Long): Boolean {
        val since = r.readySince ?: return false
        return tunnelQuiet || nowMs - since >= SWITCH_BACK_DEADLINE_MS
    }

    /** Traffic of the app (the tunnel's sockets) over one sample; unknown counts as busy. */
    fun isQuiet(bytesBefore: Long, bytesAfter: Long): Boolean {
        if (bytesBefore < 0 || bytesAfter < 0) return false
        return bytesAfter - bytesBefore <= QUIET_MAX_BYTES
    }

    /**
     * The backup took over again at [nowMs], [sinceSwitchBackMs] after the session went back to
     * the main config (null if it never did): the end of the hold, or 0 for none.
     */
    fun flapHoldUntil(sinceSwitchBackMs: Long?, nowMs: Long): Long =
        if (sinceSwitchBackMs != null && sinceSwitchBackMs in 0..FLAP_WINDOW_MS) nowMs + FLAP_HOLD_MS else 0L

    /**
     * Key for "the last config that worked here": the kind of network and, for mobile data, the
     * operator, since a payload config usually works on one operator only. Wi-Fi networks are not
     * told apart (their names need the location permission).
     */
    fun networkKey(transport: String, operator: String?): String =
        if (transport == "cell") "cell:" + operator.orEmpty().trim().lowercase() else transport
}
