package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig

/**
 * TIM3Ray: ready-made DNS choices. Each one fills the two DNS settings that already exist (remote
 * DNS and VPN DNS), so nothing new is stored and the raw fields stay editable.
 */
enum class EasyDns(val id: String, val remote: String, val vpn: String) {
    /** The app's defaults. */
    CLOUDFLARE("cloudflare", AppConfig.DNS_PROXY, AppConfig.DNS_VPN),
    GOOGLE("google", "https://${AppConfig.DNS_GOOGLE_DOMAIN}/dns-query", "8.8.8.8"),
    QUAD9("quad9", "https://${AppConfig.DNS_QUAD9_DOMAIN}/dns-query", "9.9.9.9"),
    ADGUARD("adguard", "https://${AppConfig.DNS_ADGUARD_DOMAIN}/dns-query", "94.140.14.14"),
    ADGUARD_FAMILY("adguard-family", "https://${AppConfig.DNS_ADGUARD_FAMILY_DOMAIN}/dns-query", "94.140.14.15");

    companion object {
        /** Shown when the two settings match none of the choices. */
        const val CUSTOM_ID = "custom"

        fun byId(id: String): EasyDns? = entries.firstOrNull { it.id == id }

        /** The choice the current settings stand for; blank settings are the defaults. */
        fun idOf(remote: String?, vpn: String?): String {
            val r = remote?.trim().orEmpty().ifEmpty { AppConfig.DNS_PROXY }
            val v = vpn?.trim().orEmpty().ifEmpty { AppConfig.DNS_VPN }
            return entries.firstOrNull { it.remote == r && it.vpn == v }?.id ?: CUSTOM_ID
        }
    }
}
