package com.v2ray.ang.core

import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MuxPolicyTest {
    private val own = MuxChoice(concurrency = 32, xudpConcurrency = 16, quic = "allow")

    @Test
    fun saverOff_changesNothing() {
        assertNull(MuxPolicy.choose(isShareable = true, hasFlow = false, isSaverOn = false, own = null))
        assertEquals(own, MuxPolicy.choose(isShareable = true, hasFlow = false, isSaverOn = false, own = own))
        assertEquals(own.copy(concurrency = -1), MuxPolicy.choose(isShareable = true, hasFlow = true, isSaverOn = false, own = own))
        assertNull(MuxPolicy.choose(isShareable = false, hasFlow = false, isSaverOn = false, own = own))
    }

    @Test
    fun saverOn_sharesWithTheMeasuredValues_whateverSettingsSay() {
        val saver = MuxChoice(concurrency = 8, xudpConcurrency = 8, quic = "reject")
        assertEquals(saver, MuxPolicy.choose(isShareable = true, hasFlow = false, isSaverOn = true, own = null))
        assertEquals(saver, MuxPolicy.choose(isShareable = true, hasFlow = false, isSaverOn = true, own = own))
    }

    @Test
    fun saverOn_leavesConfigsItCannotHelpAsTheyWere() {
        assertNull(MuxPolicy.choose(isShareable = false, hasFlow = false, isSaverOn = true, own = own))
        assertNull(MuxPolicy.choose(isShareable = true, hasFlow = true, isSaverOn = true, own = null))
        assertEquals(own.copy(concurrency = -1), MuxPolicy.choose(isShareable = true, hasFlow = true, isSaverOn = true, own = own))
    }

    @Test
    fun saverHelps_onlyVlessAndVmess() {
        for (network in listOf(null, "tcp", "ws", "httpupgrade", "grpc")) {
            assertTrue(MuxPolicy.saverHelps(EConfigType.VLESS, network, null))
            assertTrue(MuxPolicy.saverHelps(EConfigType.VLESS, network, ""))
            assertTrue(MuxPolicy.saverHelps(EConfigType.VMESS, network, null))
        }
        assertFalse(MuxPolicy.saverHelps(EConfigType.VLESS, "xhttp", null))
        assertFalse(MuxPolicy.saverHelps(EConfigType.VLESS, "tcp", "xtls-rprx-vision"))
        for (type in EConfigType.entries.filter { it !in setOf(EConfigType.VLESS, EConfigType.VMESS, EConfigType.POLICYGROUP, EConfigType.PROXYCHAIN) }) {
            assertFalse(MuxPolicy.saverHelps(type, "ws", null), type.name)
        }
        assertFalse(MuxPolicy.saverHelps(null, null, null))
    }

    @Test
    fun saverHelps_groupsAndChains_whoseMembersShare() {
        assertTrue(MuxPolicy.saverHelps(EConfigType.POLICYGROUP, null, null))
        assertTrue(MuxPolicy.saverHelps(EConfigType.PROXYCHAIN, null, null))
    }
}
