package com.v2ray.ang.handler

import com.v2ray.ang.handler.HotspotAddressPolicy.Action
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HotspotAddressPolicyTest {

    @Test
    fun firstAddress_isRememberedQuietly() {
        assertEquals(Action.REMEMBER, HotspotAddressPolicy.decide(null, "192.168.12.1"))
        assertEquals(Action.REMEMBER, HotspotAddressPolicy.decide("", "192.168.12.1"))
    }

    @Test
    fun sameAddress_doesNothing_aNewOneNotifies() {
        assertEquals(Action.NONE, HotspotAddressPolicy.decide("192.168.12.1", "192.168.12.1"))
        assertEquals(Action.NOTIFY, HotspotAddressPolicy.decide("192.168.12.1", "192.168.205.1"))
    }

    @Test
    fun noAddress_doesNothing() {
        assertEquals(Action.NONE, HotspotAddressPolicy.decide("192.168.12.1", null))
        assertEquals(Action.NONE, HotspotAddressPolicy.decide(null, ""))
    }

    @Test
    fun preferred_wifiHotspotFirst_thenUsb_thenBluetooth_thenOthers() {
        assertEquals(
            listOf("wlan1", "ap0", "rndis0", "bt-pan", "eth9"),
            HotspotAddressPolicy.preferred(listOf("bt-pan", "eth9", "rndis0", "wlan1", "ap0")),
        )
        assertEquals(listOf("swlan0", "ncm0"), HotspotAddressPolicy.preferred(listOf("ncm0", "swlan0")))
    }

    @Test
    fun lookups_startAtOnce_andStopAfterAFewSeconds() {
        assertEquals(0L, HotspotAddressPolicy.RETRY_DELAYS_MS.first())
        assertEquals(HotspotAddressPolicy.RETRY_DELAYS_MS.sorted(), HotspotAddressPolicy.RETRY_DELAYS_MS)
        assertEquals(true, HotspotAddressPolicy.RETRY_DELAYS_MS.last() <= 10_000L)
    }
}
