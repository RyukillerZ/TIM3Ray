package com.v2ray.ang.handler

import com.v2ray.ang.dto.Tim3UpdateInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class Tim3UpdateDecisionTest {

    private val arm64 = "https://r2.example/TIM3Ray_1.0.9_arm64-v8a.apk"
    private val v7a = "https://r2.example/TIM3Ray_1.0.9_armeabi-v7a.apk"
    private val apks = mapOf("arm64-v8a" to arm64, "armeabi-v7a" to v7a)

    @Test
    fun compareVersions_isNumericPerPart() {
        assertTrue(Tim3UpdateDecision.compareVersions("1.0.10", "1.0.9") > 0)
        assertTrue(Tim3UpdateDecision.compareVersions("1.0.8", "1.0.8") == 0)
        assertTrue(Tim3UpdateDecision.compareVersions("1.0", "1.0.1") < 0)
        assertTrue(Tim3UpdateDecision.compareVersions("v1.1.0", "1.0.9") > 0)
        // A non-numeric part counts as 0 instead of crashing.
        assertTrue(Tim3UpdateDecision.compareVersions("1.0.x", "1.0.0") == 0)
    }

    @Test
    fun pickApk_usesTheFirstListedDeviceAbi() {
        assertEquals(arm64, Tim3UpdateDecision.pickApk(apks, listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals(v7a, Tim3UpdateDecision.pickApk(apks, listOf("x86", "armeabi-v7a")))
        assertNull(Tim3UpdateDecision.pickApk(apks, listOf("x86_64")))
        assertNull(Tim3UpdateDecision.pickApk(null, listOf("arm64-v8a")))
        assertNull(Tim3UpdateDecision.pickApk(mapOf("arm64-v8a" to " "), listOf("arm64-v8a")))
    }

    @Test
    fun newerVersion_returnsUpdateWithNotesAndUrl() {
        val info = Tim3UpdateInfo(version = "1.0.9", notes = "Baiki promo", apk = apks)
        val result = Tim3UpdateDecision.decide(info, "1.0.8", listOf("arm64-v8a"))
        assertTrue(result.hasUpdate)
        assertEquals("1.0.9", result.latestVersion)
        assertEquals("Baiki promo", result.releaseNotes)
        assertEquals(arm64, result.downloadUrl)
    }

    @Test
    fun sameOrOlderVersion_isNoUpdate() {
        assertFalse(Tim3UpdateDecision.decide(Tim3UpdateInfo("1.0.8", null, apks), "1.0.8", listOf("arm64-v8a")).hasUpdate)
        assertFalse(Tim3UpdateDecision.decide(Tim3UpdateInfo("1.0.7", null, apks), "1.0.8", listOf("arm64-v8a")).hasUpdate)
    }

    @Test
    fun missingOrEmptyVersion_isNoUpdate() {
        assertFalse(Tim3UpdateDecision.decide(null, "1.0.8", listOf("arm64-v8a")).hasUpdate)
        assertFalse(Tim3UpdateDecision.decide(Tim3UpdateInfo(), "1.0.8", listOf("arm64-v8a")).hasUpdate)
        assertFalse(Tim3UpdateDecision.decide(Tim3UpdateInfo(version = " "), "1.0.8", listOf("arm64-v8a")).hasUpdate)
    }

    @Test
    fun singleUrl_isUsedWhenNoAbiEntryMatches() {
        val one = "https://r2.example/TIM3Ray-1.0.1.apk"
        val onlyUrl = Tim3UpdateDecision.decide(Tim3UpdateInfo("1.0.1", null, null, one), "1.0.0", listOf("arm64-v8a"))
        assertEquals(one, onlyUrl.downloadUrl)
        // A matching ABI entry still wins over the single url.
        val both = Tim3UpdateDecision.decide(Tim3UpdateInfo("1.0.9", null, apks, one), "1.0.8", listOf("arm64-v8a"))
        assertEquals(arm64, both.downloadUrl)
    }

    @Test
    fun newerVersionWithoutApkForDevice_throws() {
        assertThrows<IllegalStateException> {
            Tim3UpdateDecision.decide(Tim3UpdateInfo("1.0.9", null, apks), "1.0.8", listOf("x86_64"))
        }
    }
}
