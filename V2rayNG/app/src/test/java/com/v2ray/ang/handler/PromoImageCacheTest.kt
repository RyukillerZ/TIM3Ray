package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PromoImageCacheTest {

    private val a = "https://pub-x.r2.dev/ads/abc-11111.gif"
    private val b = "https://pub-x.r2.dev/ads/def-22222.jpg"

    private fun writes(vararg bytes: Byte): (File) -> Boolean = { f -> f.writeBytes(bytes); true }

    @Test
    fun empty_returnsNull_folderNotNeededYet(@TempDir root: File) {
        val cache = PromoImageCache(File(root, "promo"))
        assertNull(cache.get(a))
        assertFalse(File(root, "promo").exists())
    }

    @Test
    fun store_thenGet_sameFileAndBytes(@TempDir root: File) {
        val cache = PromoImageCache(File(root, "promo"))
        val stored = cache.store(a, writes(1, 2, 3, 4))
        assertEquals(stored, cache.get(a))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), cache.get(a)!!.readBytes())
        assertNull(cache.get(b))
    }

    @Test
    fun newPicture_replacesTheOld_onlyOneFileKept(@TempDir root: File) {
        val dir = File(root, "promo")
        val cache = PromoImageCache(dir)
        cache.store(a, writes(1))
        cache.store(b, writes(2, 2))
        assertNull(cache.get(a))
        assertArrayEquals(byteArrayOf(2, 2), cache.get(b)!!.readBytes())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun failedOrEmptyDownload_storesNothing_andLeavesNoTempFile(@TempDir root: File) {
        val dir = File(root, "promo")
        val cache = PromoImageCache(dir)
        cache.store(a, writes(7)) // an older picture stays when the new download fails
        assertNull(cache.store(b) { f -> f.writeBytes(byteArrayOf(1, 2)); false }) // e.g. too big, stopped
        assertNull(cache.store(b) { true })                                        // nothing written
        assertNull(cache.store(b) { error("network gone") })                       // download threw
        assertNull(cache.get(b))
        assertArrayEquals(byteArrayOf(7), cache.get(a)!!.readBytes())
        assertEquals(listOf(cache.get(a)!!.name), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun remove_dropsTheFile_emptyFileCountsAsMissing(@TempDir root: File) {
        val dir = File(root, "promo")
        val cache = PromoImageCache(dir)
        cache.store(a, writes(9))
        cache.remove(a)
        assertNull(cache.get(a))
        // A zero-length leftover (e.g. disk full) is treated as not cached.
        cache.store(b, writes(1)); dir.listFiles()!!.first().writeBytes(ByteArray(0))
        assertNull(cache.get(b))
    }

    @Test
    fun unwritableFolder_failsQuietly(@TempDir root: File) {
        val blocker = File(root, "promo").apply { writeText("not a folder") }
        val cache = PromoImageCache(blocker)
        assertNull(cache.store(a, writes(1)))
        assertNull(cache.get(a))
        assertTrue(blocker.isFile)
    }
}
