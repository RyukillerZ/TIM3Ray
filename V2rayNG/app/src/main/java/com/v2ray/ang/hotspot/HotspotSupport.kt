package com.v2ray.ang.hotspot

import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Whether this phone can route its hotspot into TIM3Ray. */
enum class HotspotSupport {
    READY,

    /** Android 11 or 12 with a hotspot module from before Google added what this needs: an update brings it. */
    NEEDS_SYSTEM_UPDATE,

    /** Android 10 and older: no Wireless debugging, and no such module that could be updated. */
    TOO_OLD;

    companion object {
        /** Every Android from this one on has it. */
        private const val ALWAYS_SINCE_SDK = Build.VERSION_CODES.TIRAMISU
        private const val MODULE = "/apex/com.android.tethering/javalib/framework-tethering.jar"
        private const val NEEDED = "setPreferTestNetworks"

        /** Android versions where [read] has to look into the module. */
        fun isUncertain(sdk: Int): Boolean = sdk in Build.VERSION_CODES.R until ALWAYS_SINCE_SDK

        /** Reads a file of Android's on 11 to 12L: not for the main thread. */
        fun read(
            sdk: Int = Build.VERSION.SDK_INT,
            module: File = File(MODULE),
            onUnreadable: (IOException) -> Unit = ::logUnreadable,
        ): HotspotSupport = when {
            sdk >= ALWAYS_SINCE_SDK -> READY
            !isUncertain(sdk) -> TOO_OLD
            else -> try {
                if (hasInDex(module, NEEDED)) READY else NEEDS_SYSTEM_UPDATE
            } catch (e: IOException) {
                // Cannot be told from here. The start then says whether it works.
                onUnreadable(e)
                READY
            }
        }

        private fun logUnreadable(e: IOException) =
            LogUtil.w(AppConfig.TAG, "Hotspot: could not read Android's hotspot module (component=tim3-tether)", e)

        /** Apps may not ask for hidden methods by name, but the names stand in the module's code. */
        private fun hasInDex(jar: File, name: String): Boolean = ZipFile(jar).use { zip ->
            zip.entries().asSequence().filter { it.name.endsWith(".dex") }.any { entry ->
                val text = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
                name in text
            }
        }
    }
}
