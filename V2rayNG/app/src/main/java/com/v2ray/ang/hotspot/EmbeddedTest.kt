package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
import com.v2ray.ang.BuildConfig

/**
 * Emulators have no Wi-Fi hotspot and the test harness cannot type Android's pairing code, so a
 * TIM3Ray Uji build can be told to skip mDNS/pairing: it then treats the built-in transport as paired
 * and waits for the shell helper that the test launches with the starter directly. Never on a release.
 */
internal object EmbeddedTest {

    @SuppressLint("PrivateApi")
    fun isManual(): Boolean {
        if (!BuildConfig.HOTSPOT_TEST) return false
        return runCatching {
            val value = Class.forName("android.os.SystemProperties")
                .getMethod("get", String::class.java).invoke(null, "debug.tim3.embedded") as String
            value == "1"
        }.getOrDefault(false)
    }
}
