package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoSwitchPolicyTest {

    private fun vless(server: String, port: String = "443", path: String = "/ws", name: String = server, uuid: String = "u1") =
        ProfileItem.create(EConfigType.VLESS).apply {
            remarks = name
            this.server = server
            serverPort = port
            network = "ws"
            this.path = path
            password = uuid
        }

    private fun ssh(server: String, user: String = "user", payload: String? = null) =
        ProfileItem.create(EConfigType.SSH).apply {
            this.server = server
            serverPort = "22"
            username = user
            password = "p"
            sshPayload = payload
        }

    private fun entries(vararg fps: String) = fps.mapIndexed { i, fp -> AutoSwitchPolicy.Entry("g$i", fp) }

    @Test
    fun fingerprint_ignoresNameAndCredentials_butNotTheEndpoint() {
        val a = AutoSwitchPolicy.fingerprint(vless("sg.example.net"))
        assertNotNull(a)
        assertEquals(a, AutoSwitchPolicy.fingerprint(vless("SG.example.net", name = "SG [exp 20/12]", uuid = "renewed")))
        assertNotEquals(a, AutoSwitchPolicy.fingerprint(vless("sg.example.net", port = "80")))
        assertNotEquals(a, AutoSwitchPolicy.fingerprint(vless("sg.example.net", path = "/other")))
        assertNotEquals(a, AutoSwitchPolicy.fingerprint(vless("my.example.net")))

        val s = AutoSwitchPolicy.fingerprint(ssh("h"))
        assertEquals(s, AutoSwitchPolicy.fingerprint(ssh("h", user = "renewed-user")))
        assertNotEquals(s, AutoSwitchPolicy.fingerprint(ssh("h", payload = "GET / HTTP/1.1[crlf][crlf]")))
    }

    @Test
    fun hotspotSocksHttpAndServerless_cannotTakePart() {
        val socks = ProfileItem.create(EConfigType.SOCKS).apply { server = "192.168.43.1"; serverPort = "10808" }
        val http = ProfileItem.create(EConfigType.HTTP).apply { server = "192.168.43.1"; serverPort = "10808" }
        assertNull(AutoSwitchPolicy.fingerprint(socks))
        assertNull(AutoSwitchPolicy.fingerprint(http))
        assertNull(AutoSwitchPolicy.fingerprint(vless(" ")))
        assertFalse(AutoSwitchPolicy.isEligible(EConfigType.SOCKS))
        assertFalse(AutoSwitchPolicy.isEligible(EConfigType.HTTP))
        assertFalse(AutoSwitchPolicy.isEligible(EConfigType.POLICYGROUP))
        assertTrue(AutoSwitchPolicy.isEligible(EConfigType.SSH))
        assertTrue(AutoSwitchPolicy.isEligible(EConfigType.VLESS))
    }

    @Test
    fun resolve_followsTheUsersOrder_afterGuidsChange_andCountsMissing() {
        val a = vless("a.example")
        val b = ssh("b.example")
        val fa = AutoSwitchPolicy.fingerprint(a)!!
        val fb = AutoSwitchPolicy.fingerprint(b)!!
        // A subscription update gave both configs new GUIDs and a new list order.
        val profiles = listOf("new-b" to b, "new-a" to a, "other" to vless("c.example"))
        val r = AutoSwitchPolicy.resolve(listOf(fa, "gone-fingerprint", fb), profiles)
        assertEquals(listOf("new-a", "new-b"), r.entries.map { it.guid })
        assertEquals(1, r.missing)
        assertEquals(AutoSwitchPolicy.Resolved(emptyList(), 0), AutoSwitchPolicy.resolve(emptyList(), profiles))
    }

    @Test
    fun resolve_sameEndpointTwice_takesTwoDifferentConfigs() {
        val one = vless("same.example", uuid = "1")
        val two = vless("same.example", uuid = "2")
        val fp = AutoSwitchPolicy.fingerprint(one)!!
        val r = AutoSwitchPolicy.resolve(listOf(fp, fp, fp), listOf("g1" to one, "g2" to two))
        assertEquals(listOf("g1", "g2"), r.entries.map { it.guid })
        assertEquals(1, r.missing)
    }

    @Test
    fun isActive_needsTheSwitch_anEligibleConfig_andAnotherOne() {
        assertTrue(AutoSwitchPolicy.isActive(true, EConfigType.VLESS, "a", listOf("a", "b")))
        assertTrue(AutoSwitchPolicy.isActive(true, EConfigType.SSH, "x", listOf("a"))) // started outside the list
        assertFalse(AutoSwitchPolicy.isActive(false, EConfigType.VLESS, "a", listOf("a", "b")))
        assertFalse(AutoSwitchPolicy.isActive(true, EConfigType.SOCKS, null, listOf("a", "b"))) // hotspot client
        assertFalse(AutoSwitchPolicy.isActive(true, EConfigType.VLESS, "a", listOf("a")))
        assertFalse(AutoSwitchPolicy.isActive(true, EConfigType.VLESS, "a", emptyList()))
        assertFalse(AutoSwitchPolicy.isActive(true, null, null, listOf("a", "b")))
    }

    @Test
    fun startGuid_prefersTheLastWorkingConfigOnlyForAListConfig() {
        val order = entries("a", "b", "c")
        assertEquals("g2", AutoSwitchPolicy.startGuid("a", order, "c"))
        assertNull(AutoSwitchPolicy.startGuid("a", order, "a")) // already on it
        assertNull(AutoSwitchPolicy.startGuid("a", order, null)) // nothing worked here yet
        assertNull(AutoSwitchPolicy.startGuid("x", order, "c")) // picked from outside the list: respected
        assertNull(AutoSwitchPolicy.startGuid(null, order, "c"))
        assertNull(AutoSwitchPolicy.startGuid("a", order, "removed"))
    }

    @Test
    fun next_goesDownTheList_wraps_skipsTried_andEndsTheRound() {
        val order = entries("a", "b", "c")
        assertEquals("b", AutoSwitchPolicy.next(order, "a", setOf("a"), emptyMap(), 0)?.fingerprint)
        assertEquals("a", AutoSwitchPolicy.next(order, "c", setOf("c"), emptyMap(), 0)?.fingerprint)
        assertEquals("c", AutoSwitchPolicy.next(order, "a", setOf("a", "b"), emptyMap(), 0)?.fingerprint)
        assertNull(AutoSwitchPolicy.next(order, "c", setOf("a", "b", "c"), emptyMap(), 0))
        // The running config was picked outside the list: start at the top.
        assertEquals("a", AutoSwitchPolicy.next(order, "x", setOf("x"), emptyMap(), 0)?.fingerprint)
        assertNull(AutoSwitchPolicy.next(emptyList(), "a", emptySet(), emptyMap(), 0))
    }

    @Test
    fun next_triesCoolingConfigsLast() {
        val order = entries("a", "b", "c")
        val cooling = mapOf("b" to 1_000L)
        assertEquals("c", AutoSwitchPolicy.next(order, "a", setOf("a"), cooling, 500)?.fingerprint)
        // Cool-down over: back in order.
        assertEquals("b", AutoSwitchPolicy.next(order, "a", setOf("a"), cooling, 1_000)?.fingerprint)
        // Only a cooling config is left: it is still tried.
        assertEquals("b", AutoSwitchPolicy.next(order, "a", setOf("a", "c"), cooling, 500)?.fingerprint)
    }

    @Test
    fun watchdog_switchesOnlyAfterTheReloadOfTheSameConfigFailed() {
        assertEquals(ReconnectPolicy.FAILURES_BEFORE_RELOAD + 1, AutoSwitchPolicy.SWITCH_AFTER_FAILURES)
        assertFalse(AutoSwitchPolicy.shouldSwitch(1))
        assertFalse(AutoSwitchPolicy.shouldSwitch(ReconnectPolicy.FAILURES_BEFORE_RELOAD))
        assertTrue(AutoSwitchPolicy.shouldSwitch(ReconnectPolicy.FAILURES_BEFORE_RELOAD + 1))
        assertTrue(AutoSwitchPolicy.shouldSwitch(6))
    }

    @Test
    fun timeout_choicesAndDefault() {
        assertEquals(5_000L, AutoSwitchPolicy.timeoutMs(5))
        assertEquals(10_000L, AutoSwitchPolicy.timeoutMs(10))
        assertEquals(8_000L, AutoSwitchPolicy.timeoutMs(null))
        assertEquals(8_000L, AutoSwitchPolicy.timeoutMs(3))
        assertEquals(8_000L, AutoSwitchPolicy.timeoutMs(60))
    }

    @Test
    fun networkKey_separatesOperatorsOnMobileData() {
        assertEquals("cell:celcom", AutoSwitchPolicy.networkKey("cell", " Celcom "))
        assertNotEquals(AutoSwitchPolicy.networkKey("cell", "Maxis"), AutoSwitchPolicy.networkKey("cell", "Digi"))
        assertEquals("wifi", AutoSwitchPolicy.networkKey("wifi", "Celcom"))
        assertEquals("cell:", AutoSwitchPolicy.networkKey("cell", null))
    }
}
