package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.RulesetItem

/**
 * TIM3Ray: simple "this website goes this way" rules on top of the routing rules that already
 * exist. A site rule is an ordinary [RulesetItem] near the top of the list (the first match wins),
 * so the advanced editor can still change it. Pure, JVM-tested.
 */
object SiteRules {

    enum class Target(val tag: String, val title: String) {
        VPN(AppConfig.TAG_PROXY, "VPN"),
        DIRECT(AppConfig.TAG_DIRECT, "Direct"),
        BLOCK(AppConfig.TAG_BLOCKED, "Block"),
    }

    /** [bad] holds the entries that are neither a site nor an IP address. */
    data class Sites(val domains: List<String>, val ips: List<String>, val bad: List<String>) {
        val isEmpty: Boolean get() = domains.isEmpty() && ips.isEmpty()
    }

    const val ID_PREFIX = "tim3-site-"
    private const val DOMAIN_PREFIX = "domain:"
    private val LABEL = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")
    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(/(\d{1,2}))?""")

    /** Sites typed or pasted as links, names or IPv4 addresses, separated by commas, spaces or lines. */
    fun parse(text: String): Sites {
        val domains = LinkedHashSet<String>()
        val ips = LinkedHashSet<String>()
        val bad = LinkedHashSet<String>()
        text.split(',', ';', ' ', '\n', '\r', '\t').map { it.trim() }.filter { it.isNotEmpty() }.forEach { entry ->
            if (IPV4.matches(entry)) {
                if (ipv4(entry) != null) ips += entry else bad += entry
                return@forEach
            }
            val host = hostOf(entry)
            when {
                host == null -> bad += entry
                ipv4(host) != null -> ips += host
                else -> domains += host
            }
        }
        return Sites(domains.toList(), ips.toList(), bad.toList())
    }

    /** The bare site name in [entry]: no scheme, path, port, user or leading "www."; null when it is not one. */
    private fun hostOf(entry: String): String? {
        val host = entry.lowercase()
            .substringAfter("://")
            .substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
            .substringBefore(':')
            .removePrefix("*.").removePrefix("www.").trimEnd('.')
        if (host.length !in 3..253) return null
        if (ipv4(host) != null) return host
        val ascii = try {
            java.net.IDN.toASCII(host)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val labels = ascii.split('.')
        if (labels.size < 2 || labels.any { !it.matches(LABEL) }) return null
        // 999.1.1.1 and the like are mistyped addresses, not names.
        if (labels.last().all { it.isDigit() }) return null
        return ascii
    }

    private fun ipv4(text: String): String? {
        val m = IPV4.matchEntire(text) ?: return null
        if ((1..4).any { m.groupValues[it].toInt() > 255 }) return null
        if (m.groupValues[6].isNotEmpty() && m.groupValues[6].toInt() > 32) return null
        return text
    }

    /**
     * [rules] with [sites] sent to [target]. A site that an earlier site rule already sent somewhere
     * moves to the new target; rules that were not made here are never changed.
     * One rule per kind, as a rule with both domains and addresses would need both to match.
     */
    fun apply(rules: List<RulesetItem>, sites: Sites, target: Target, newId: () -> String): List<RulesetItem> {
        if (sites.isEmpty) return rules
        val domains = sites.domains.map { DOMAIN_PREFIX + it }
        val kept = rules.mapNotNull { rule ->
            if (!rule.id.startsWith(ID_PREFIX)) return@mapNotNull rule
            val d = rule.domain.orEmpty() - domains.toSet()
            val i = rule.ip.orEmpty() - sites.ips.toSet()
            when {
                d.size == rule.domain.orEmpty().size && i.size == rule.ip.orEmpty().size -> rule
                d.isEmpty() && i.isEmpty() -> null
                else -> rule.copy(
                    domain = d.ifEmpty { null },
                    ip = i.ifEmpty { null },
                    remarks = title(d.map { it.removePrefix(DOMAIN_PREFIX) } + i, targetOf(rule)),
                )
            }
        }
        val added = buildList {
            if (domains.isNotEmpty()) add(rule(newId(), target, sites.domains, domain = domains, ip = null))
            if (sites.ips.isNotEmpty()) add(rule(newId(), target, sites.ips, domain = null, ip = sites.ips))
        }
        val at = kept.takeWhile { isQuicBlock(it) }.size
        return kept.take(at) + added + kept.drop(at)
    }

    /**
     * The presets start with "block UDP 443" so that apps fall back from QUIC to TCP. Site rules go
     * below it: otherwise a site sent to the VPN would start using QUIC again.
     */
    private fun isQuicBlock(rule: RulesetItem): Boolean =
        rule.outboundTag == AppConfig.TAG_BLOCKED && rule.port == "443" && rule.network == "udp" &&
            rule.domain.isNullOrEmpty() && rule.ip.isNullOrEmpty()

    private fun rule(id: String, target: Target, names: List<String>, domain: List<String>?, ip: List<String>?) =
        RulesetItem(
            id = ID_PREFIX + id,
            remarks = title(names, target),
            domain = domain,
            ip = ip,
            outboundTag = target.tag,
            enabled = true,
            // Kept when a preset is imported over the rules.
            locked = true,
        )

    private fun targetOf(rule: RulesetItem): Target = Target.entries.firstOrNull { it.tag == rule.outboundTag } ?: Target.VPN

    private fun title(names: List<String>, target: Target): String {
        val more = if (names.size > 1) " +${names.size - 1}" else ""
        return "${names.first()}$more → ${target.title}"
    }
}
