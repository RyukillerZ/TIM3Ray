package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
import com.v2ray.ang.BuildConfig

/** Settings of the emulator test (`setprop debug.tim3.…`). They read as unset in every other build. */
internal object TestSwitches {

    /** The test itself reaches the emulator through adbd's port, so there the app must keep that one. */
    fun adbPort(): Int? = if (BuildConfig.HOTSPOT_TEST) read("debug.tim3.adb.port")?.toIntOrNull() else null

    /** Behaves like the Android 17 versions that let no app change USB debugging. */
    fun isDebuggingRefused(): Boolean = BuildConfig.HOTSPOT_TEST && read("debug.tim3.adb.refused") == "1"

    @SuppressLint("PrivateApi")
    fun read(property: String): String? {
        if (!BuildConfig.HOTSPOT_TEST) return null
        return runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, property) as String
        }.getOrNull()
    }
}
