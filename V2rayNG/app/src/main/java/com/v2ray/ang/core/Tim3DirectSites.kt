package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig

/**
 * TIM3Ray: sites that go out on the device's own internet (the "direct" outbound) instead of
 * through the VPN server.
 *
 * Shopee: on 1 Dec 2026 the Shopee app and shopee.com.my in Chrome did not load through the
 * TIM3VPN server, while the server log showed every Shopee connection forwarded (`-> default`)
 * and Shopee loaded fine without the VPN. Sending Shopee direct keeps it working while every
 * other app stays on the VPN. Matching needs sniffing (on by default) to learn the domain.
 */
object Tim3DirectSites {

    /** geosite:shopee holds Shopee's own domains; images and ShopeePay live on separate domains. */
    val SHOPEE_DOMAINS: List<String> = listOf(
        "geosite:shopee",
        "domain:susercontent.com",
        "domain:shopeepay.com.my",
    )

    fun shopeeDirectRule(): V2rayConfig.RoutingBean.RulesBean =
        V2rayConfig.RoutingBean.RulesBean(
            domain = ArrayList(SHOPEE_DOMAINS),
            outboundTag = AppConfig.TAG_DIRECT,
        )
}
