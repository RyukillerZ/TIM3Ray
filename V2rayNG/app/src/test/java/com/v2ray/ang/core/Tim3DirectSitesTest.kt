package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Tim3DirectSitesTest {
    @Test
    fun shopeeRuleSendsShopeeDomainsDirect() {
        val rule = Tim3DirectSites.shopeeDirectRule()
        assertEquals(AppConfig.TAG_DIRECT, rule.outboundTag)
        assertEquals("field", rule.type)
        assertEquals(Tim3DirectSites.SHOPEE_DOMAINS, rule.domain)
        assertTrue(rule.domain!!.contains("geosite:shopee"))
        assertTrue(rule.domain!!.contains("domain:susercontent.com"))
    }

    @Test
    fun eachRuleIsAFreshListSoConfigEditsDoNotLeakBack() {
        val first = Tim3DirectSites.shopeeDirectRule().domain as MutableList<String>
        first.add("domain:example.com")
        assertEquals(Tim3DirectSites.SHOPEE_DOMAINS, Tim3DirectSites.shopeeDirectRule().domain)
    }
}
