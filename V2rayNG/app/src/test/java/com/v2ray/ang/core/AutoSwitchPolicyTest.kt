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

    // ── 1.0.3/1.0.4: main config plus backups, going back to the main config ──

    @Test
    fun chain_isMainThenEveryBackupInOrder_withoutMainOrRepeats() {
        val main = AutoSwitchPolicy.Entry("gm", "m")
        // 1.0.4: several backups, in the user's order
        assertEquals(listOf("m", "b", "c", "d"), AutoSwitchPolicy.chain(main, entries("b", "c", "d")).map { it.fingerprint })
        // 1.0.3 saved one backup
        assertEquals(listOf(main, AutoSwitchPolicy.Entry("g0", "b")), AutoSwitchPolicy.chain(main, entries("b")))
        // 1.0.2 lists could hold the main config itself; it is not tried twice, nor is a repeated entry
        assertEquals(listOf("m", "c", "d"), AutoSwitchPolicy.chain(main, entries("m", "c", "d", "c")).map { it.fingerprint })
        assertEquals(listOf(main), AutoSwitchPolicy.chain(main, entries("m")))
        assertEquals(listOf(main), AutoSwitchPolicy.chain(main, emptyList()))
        assertEquals(emptyList<AutoSwitchPolicy.Entry>(), AutoSwitchPolicy.chain(null, entries("b")))
    }

    @Test
    fun chain_roundOrder_mainFirstThenBackups_andFromALaterBackupItWrapsToMain() {
        val main = AutoSwitchPolicy.Entry("gm", "m")
        val chain = AutoSwitchPolicy.chain(main, entries("b", "c", "d"))
        // connecting on the main config: b, then c, then d
        assertEquals("b", AutoSwitchPolicy.next(chain, "m", setOf("m"), emptyMap(), 0L)?.fingerprint)
        assertEquals("c", AutoSwitchPolicy.next(chain, "b", setOf("m", "b"), emptyMap(), 0L)?.fingerprint)
        assertEquals("d", AutoSwitchPolicy.next(chain, "c", setOf("m", "b", "c"), emptyMap(), 0L)?.fingerprint)
        assertNull(AutoSwitchPolicy.next(chain, "d", setOf("m", "b", "c", "d"), emptyMap(), 0L))
        // backup c fails mid-session: d, then the main config, then b
        assertEquals("d", AutoSwitchPolicy.next(chain, "c", setOf("c"), emptyMap(), 0L)?.fingerprint)
        assertEquals("m", AutoSwitchPolicy.next(chain, "d", setOf("c", "d"), emptyMap(), 0L)?.fingerprint)
        assertEquals("b", AutoSwitchPolicy.next(chain, "m", setOf("c", "d", "m"), emptyMap(), 0L)?.fingerprint)
    }

    @Test
    fun recovery_firstTestAfter3Min_thenEvery6_then15AfterThreeFailures() {
        var r = AutoSwitchPolicy.startRecovery(nowMs = 0L)
        assertFalse(AutoSwitchPolicy.recoveryCheckDue(r, 179_999L))
        assertTrue(AutoSwitchPolicy.recoveryCheckDue(r, 180_000L))
        r = AutoSwitchPolicy.afterRecoveryCheck(r, passed = false, nowMs = 180_000L)
        assertEquals(180_000L + 6 * 60_000L, r.nextCheckAt)
        r = AutoSwitchPolicy.afterRecoveryCheck(r, passed = false, nowMs = r.nextCheckAt)
        r = AutoSwitchPolicy.afterRecoveryCheck(r, passed = false, nowMs = 1_000_000L)
        assertEquals(3, r.fails)
        assertEquals(1_000_000L + 15 * 60_000L, r.nextCheckAt)
        assertNull(r.readySince)
    }

    @Test
    fun recovery_needsTwoPassesInARow_aFailureStartsOver() {
        var r = AutoSwitchPolicy.startRecovery(0L)
        r = AutoSwitchPolicy.afterRecoveryCheck(r, passed = true, nowMs = 200_000L)
        assertNull(r.readySince)
        // The second test is due at the next probe.
        assertTrue(AutoSwitchPolicy.recoveryCheckDue(r, 200_000L))
        val failed = AutoSwitchPolicy.afterRecoveryCheck(r, passed = false, nowMs = 380_000L)
        assertEquals(0, failed.passes)
        assertNull(failed.readySince)
        r = AutoSwitchPolicy.afterRecoveryCheck(r, passed = true, nowMs = 380_000L)
        assertEquals(380_000L, r.readySince)
        assertFalse(AutoSwitchPolicy.recoveryCheckDue(r, 999_999L), "no more tests once confirmed")
    }

    @Test
    fun switchBack_waitsForAQuietTunnel_atMost15Min() {
        val waiting = AutoSwitchPolicy.Recovery(passes = 1, nextCheckAt = 0L)
        assertFalse(AutoSwitchPolicy.shouldSwitchBack(waiting, tunnelQuiet = true, nowMs = 0L))
        val ready = AutoSwitchPolicy.Recovery(passes = 2, nextCheckAt = 0L, readySince = 1_000L)
        assertTrue(AutoSwitchPolicy.shouldSwitchBack(ready, tunnelQuiet = true, nowMs = 1_000L))
        assertFalse(AutoSwitchPolicy.shouldSwitchBack(ready, tunnelQuiet = false, nowMs = 1_000L + 15 * 60_000L - 1))
        assertTrue(AutoSwitchPolicy.shouldSwitchBack(ready, tunnelQuiet = false, nowMs = 1_000L + 15 * 60_000L))
    }

    @Test
    fun quiet_isAtMost20KbInTheSample_unknownCountersAreBusy() {
        assertTrue(AutoSwitchPolicy.isQuiet(1_000L, 21_000L))
        assertFalse(AutoSwitchPolicy.isQuiet(1_000L, 21_001L))
        assertFalse(AutoSwitchPolicy.isQuiet(-1L, 5L))
        assertFalse(AutoSwitchPolicy.isQuiet(5L, -1L))
    }

    @Test
    fun flapping_holdsTheBackup30Min_onlyWhenTheMainConfigFailedWithin10Min() {
        assertEquals(1_000L + 30 * 60_000L, AutoSwitchPolicy.flapHoldUntil(sinceSwitchBackMs = 60_000L, nowMs = 1_000L))
        assertEquals(1_000L + 30 * 60_000L, AutoSwitchPolicy.flapHoldUntil(sinceSwitchBackMs = 10 * 60_000L, nowMs = 1_000L))
        assertEquals(0L, AutoSwitchPolicy.flapHoldUntil(sinceSwitchBackMs = 10 * 60_000L + 1, nowMs = 1_000L))
        assertEquals(0L, AutoSwitchPolicy.flapHoldUntil(sinceSwitchBackMs = null, nowMs = 1_000L))
        // A hold pushes the first test of the main config past its end.
        assertEquals(5_000_000L, AutoSwitchPolicy.startRecovery(nowMs = 0L, holdUntil = 5_000_000L).nextCheckAt)
    }

    @Test
    fun restart_carriesTheSessionOn_onlyWhenAutoSwitchPickedTheConfigInUse() {
        // on a backup auto-switch picked: carried
        assertEquals(AutoSwitchPolicy.Carried("main", "b2"), AutoSwitchPolicy.carryOverRestart("main", "b2", "b2"))
        // the user selected another config before the restart: start afresh with it
        assertNull(AutoSwitchPolicy.carryOverRestart("main", "b2", "other"))
        // on the main config, or auto-switch never picked one: nothing to carry
        assertNull(AutoSwitchPolicy.carryOverRestart("main", "main", "main"))
        assertNull(AutoSwitchPolicy.carryOverRestart("main", null, "main"))
        assertNull(AutoSwitchPolicy.carryOverRestart(null, "b2", "b2"))
    }

    @Test
    fun start_mainConfigComesFromTheRestart_whileItStillApplies() {
        val carried = AutoSwitchPolicy.Carried("main", "b2")
        assertEquals("main", AutoSwitchPolicy.sessionPrimary(carried, "b2", carriedPrimaryExists = true))
        // the main config was deleted meanwhile, or the selection changed: the selection is the main config
        assertEquals("b2", AutoSwitchPolicy.sessionPrimary(carried, "b2", carriedPrimaryExists = false))
        assertEquals("other", AutoSwitchPolicy.sessionPrimary(carried, "other", carriedPrimaryExists = true))
        // an ordinary start
        assertEquals("sel", AutoSwitchPolicy.sessionPrimary(null, "sel", carriedPrimaryExists = false))
        assertNull(AutoSwitchPolicy.sessionPrimary(null, null, carriedPrimaryExists = false))
    }
}
