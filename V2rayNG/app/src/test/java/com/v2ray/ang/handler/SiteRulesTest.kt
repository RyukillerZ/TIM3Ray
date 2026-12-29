package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.handler.SiteRules.Target
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SiteRulesTest {

    private var next = 0
    private val ids = { (++next).toString() }
    private val quic = RulesetItem(id = "q", remarks = "Block udp443", outboundTag = "block", port = "443", network = "udp")
    private val lan = RulesetItem(id = "l", remarks = "LAN", outboundTag = "direct", ip = listOf("geoip:private"))
    private val mine = RulesetItem(id = "m", remarks = "mine", outboundTag = "proxy", domain = listOf("domain:shopee.com.my"))

    private fun add(rules: List<RulesetItem>, text: String, target: Target) =
        SiteRules.apply(rules, SiteRules.parse(text), target, ids)

    @Test
    fun parse_takesLinksNamesAndAddresses() {
        val s = SiteRules.parse("https://www.Shopee.com.my/cart?x=1, maybank2u.com.my:443\n *.astro.com.my  1.2.3.4 10.0.0.0/8 http://8.8.8.8/x")
        assertEquals(listOf("shopee.com.my", "maybank2u.com.my", "astro.com.my"), s.domains)
        assertEquals(listOf("1.2.3.4", "10.0.0.0/8", "8.8.8.8"), s.ips)
        assertTrue(s.bad.isEmpty())
    }

    @Test
    fun parse_reportsWhatIsNotASite() {
        assertEquals(listOf("shopee"), SiteRules.parse("shopee").bad)
        assertEquals(listOf("999.1.1.1", "1.2.3.4/40", "a..b", "-x.com"), SiteRules.parse("999.1.1.1 1.2.3.4/40 a..b -x.com").bad)
        assertTrue(SiteRules.parse(" , \n").isEmpty)
        assertTrue(SiteRules.parse(" , \n").bad.isEmpty())
    }

    @Test
    fun parse_internationalNameBecomesAscii() {
        assertEquals(listOf("xn--mnchen-3ya.de"), SiteRules.parse("münchen.de").domains)
    }

    @Test
    fun rule_goesBelowTheQuicBlock_aboveEverythingElse_andLeavesOthersAlone() {
        val rules = add(listOf(quic, lan, mine), "shopee.com.my", Target.DIRECT)
        assertEquals(listOf("q", "tim3-site-1", "l", "m"), rules.map { it.id })
        assertSame(lan, rules[2])
        assertSame(mine, rules[3])
        val r = rules[1]
        assertEquals(listOf("domain:shopee.com.my"), r.domain)
        assertNull(r.ip)
        assertEquals("direct", r.outboundTag)
        assertEquals(true, r.enabled)
        assertEquals(true, r.locked)
        assertEquals("shopee.com.my → Direct", r.remarks)
    }

    @Test
    fun targets_useTheCoresTags() {
        assertEquals(listOf("proxy", "direct", "block"), Target.entries.map { it.tag })
    }

    @Test
    fun namesAndAddresses_becomeTwoRules_asOneRuleWouldNeedBothToMatch() {
        val rules = add(emptyList(), "a.com, b.com, 1.2.3.4", Target.BLOCK)
        assertEquals(2, rules.size)
        assertEquals(listOf("domain:a.com", "domain:b.com"), rules[0].domain)
        assertNull(rules[0].ip)
        assertEquals("a.com +1 → Block", rules[0].remarks)
        assertEquals(listOf("1.2.3.4"), rules[1].ip)
        assertNull(rules[1].domain)
    }

    @Test
    fun sameSiteAgain_movesInsteadOfPilingUp() {
        var rules = add(listOf(quic, lan), "a.com, b.com", Target.VPN)
        rules = add(rules, "a.com", Target.BLOCK)
        val site = rules.filter { it.id.startsWith(SiteRules.ID_PREFIX) }
        assertEquals(listOf(listOf("domain:a.com"), listOf("domain:b.com")), site.map { it.domain })
        assertEquals(listOf("block", "proxy"), site.map { it.outboundTag })
        assertEquals("b.com → VPN", site[1].remarks)
        rules = add(rules, "b.com", Target.BLOCK)
        assertEquals(2, rules.count { it.id.startsWith(SiteRules.ID_PREFIX) })
        assertEquals(4, rules.size)
    }

    @Test
    fun nothingTyped_changesNothing() {
        val rules = listOf(quic, lan)
        assertSame(rules, add(rules, "  ", Target.VPN))
    }
}
