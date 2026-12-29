package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EasyDnsTest {

    @Test
    fun defaultsAndBlankSettings_areCloudflare() {
        assertEquals("cloudflare", EasyDns.idOf(AppConfig.DNS_PROXY, AppConfig.DNS_VPN))
        assertEquals("cloudflare", EasyDns.idOf("", null))
        assertEquals("https://cloudflare-dns.com/dns-query", EasyDns.CLOUDFLARE.remote)
        assertEquals("1.1.1.1", EasyDns.CLOUDFLARE.vpn)
    }

    @Test
    fun everyChoice_isRecognisedAgain() {
        EasyDns.entries.forEach {
            assertEquals(it.id, EasyDns.idOf(it.remote, it.vpn))
            assertEquals(it, EasyDns.byId(it.id))
        }
        assertEquals(EasyDns.entries.size, EasyDns.entries.map { it.id }.toSet().size)
    }

    @Test
    fun anythingTypedByHand_isCustom_andIsNeverOverwritten() {
        assertEquals(EasyDns.CUSTOM_ID, EasyDns.idOf("https://my.dns/dns-query", "1.1.1.1"))
        assertEquals(EasyDns.CUSTOM_ID, EasyDns.idOf(EasyDns.GOOGLE.remote, EasyDns.ADGUARD.vpn))
        assertNull(EasyDns.byId(EasyDns.CUSTOM_ID))
    }

    @Test
    fun everyDohName_hasItsAddressInTheApp() {
        // Without one the DoH server's own name would need another DNS first.
        val known = mapOf(
            AppConfig.DNS_CLOUDFLARE_DNS_DOMAIN to AppConfig.DNS_CLOUDFLARE_DNS_ADDRESSES,
            AppConfig.DNS_GOOGLE_DOMAIN to AppConfig.DNS_GOOGLE_ADDRESSES,
            AppConfig.DNS_QUAD9_DOMAIN to AppConfig.DNS_QUAD9_ADDRESSES,
            AppConfig.DNS_ADGUARD_DOMAIN to AppConfig.DNS_ADGUARD_ADDRESSES,
            AppConfig.DNS_ADGUARD_FAMILY_DOMAIN to AppConfig.DNS_ADGUARD_FAMILY_ADDRESSES,
        )
        EasyDns.entries.forEach {
            val host = it.remote.removePrefix("https://").removeSuffix("/dns-query")
            assertEquals(true, known[host]?.isNotEmpty(), host)
        }
        assertEquals(true, EasyDns.ADGUARD.vpn in AppConfig.DNS_ADGUARD_ADDRESSES)
        assertEquals(true, EasyDns.ADGUARD_FAMILY.vpn in AppConfig.DNS_ADGUARD_FAMILY_ADDRESSES)
    }
}
