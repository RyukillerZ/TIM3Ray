package com.v2ray.ang.hotspot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HotspotSupportTest {

    @TempDir
    lateinit var dir: File

    private fun module(text: String): File = File(dir, "m.jar").also { file ->
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("classes.dex"))
            it.write(byteArrayOf(0, -1, 7) + text.toByteArray() + byteArrayOf(0))
        }
    }

    @Test
    fun android11To12L_dependOnTheModule() {
        for (sdk in 30..32) {
            assertEquals(HotspotSupport.READY, HotspotSupport.read(sdk, module("x setPreferTestNetworks y")))
            assertEquals(HotspotSupport.NEEDS_SYSTEM_UPDATE, HotspotSupport.read(sdk, module("startTethering")))
        }
    }

    @Test
    fun otherVersions_doNotLook() {
        val none = File(dir, "none.jar")
        assertEquals(HotspotSupport.TOO_OLD, HotspotSupport.read(29, none))
        assertEquals(HotspotSupport.READY, HotspotSupport.read(33, none))
        assertEquals(HotspotSupport.READY, HotspotSupport.read(37, none))
    }

    @Test
    fun unreadableModule_isNotCalledTooOld() {
        var reported = 0
        assertEquals(HotspotSupport.READY, HotspotSupport.read(31, File(dir, "none.jar")) { reported++ })
        assertEquals(1, reported)
    }
}
