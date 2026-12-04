package com.v2ray.ang.handler

import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.Tim3UpdateInfo

/**
 * TIM3Ray: pure update decision for version.json (no network, no Android), so it is unit-tested.
 */
object Tim3UpdateDecision {

    /** Compares dotted versions numerically ("1.0.10" > "1.0.9"); a non-numeric part counts as 0. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").split(".")
        val pb = b.trim().removePrefix("v").split(".")
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val na = pa.getOrNull(i)?.toIntOrNull() ?: 0
            val nb = pb.getOrNull(i)?.toIntOrNull() ?: 0
            if (na != nb) return na.compareTo(nb)
        }
        return 0
    }

    /** The APK URL for the first of the device's [abis] (preferred first) that version.json lists. */
    fun pickApk(apk: Map<String, String>?, abis: List<String>): String? {
        if (apk.isNullOrEmpty()) return null
        return abis.firstNotNullOfOrNull { abi -> apk[abi]?.takeIf { it.isNotBlank() } }
    }

    /**
     * No update when version.json names no version or one that is not newer. A newer version with no
     * APK for this device throws, so the screen reports a failure instead of "already latest".
     */
    fun decide(info: Tim3UpdateInfo?, currentVersion: String, abis: List<String>): CheckUpdateResult {
        val latest = info?.version?.trim()?.removePrefix("v")?.takeIf { it.isNotEmpty() }
            ?: return CheckUpdateResult(hasUpdate = false)
        if (compareVersions(latest, currentVersion) <= 0) return CheckUpdateResult(hasUpdate = false)
        val url = pickApk(info.apk, abis)
            ?: info.url?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException("No APK for this device in version.json")
        return CheckUpdateResult(
            hasUpdate = true,
            latestVersion = latest,
            releaseNotes = info.notes,
            downloadUrl = url,
        )
    }
}
