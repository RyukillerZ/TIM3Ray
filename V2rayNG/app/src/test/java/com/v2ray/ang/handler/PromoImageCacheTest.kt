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

    @Test
    fun empty_returnsNull_folderNotNeededYet(@TempDir root: File) {
        val cache = PromoImageCache(File(root, "promo"))
        assertNull(cache.get(a))
        assertFalse(File(root, "promo").exists())
    }

    @Test
    fun put_thenGet_sameBytes(@TempDir root: File) {
        val cache = PromoImageCache(File(root, "promo"))
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertTrue(cache.put(a, bytes))
        assertArrayEquals(bytes, cache.get(a))
        assertNull(cache.get(b))
    }

    @Test
    fun newPicture_replacesTheOld_onlyOneFileKept(@TempDir root: File) {
        val dir = File(root, "promo")
        val cache = PromoImageCache(dir)
        cache.put(a, byteArrayOf(1))
        cache.put(b, byteArrayOf(2, 2))
        assertNull(cache.get(a))
        assertArrayEquals(byteArrayOf(2, 2), cache.get(b))
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test
    fun emptyBytes_areNotSaved(@TempDir root: File) {
        val cache = PromoImageCache(File(root, "promo"))
        assertFalse(cache.put(a, ByteArray(0)))
        assertNull(cache.get(a))
    }

    @Test
    fun remove_dropsTheFile_emptyFileCountsAsMissing(@TempDir root: File) {
        val dir = File(root, "promo")
        val cache = PromoImageCache(dir)
        cache.put(a, byteArrayOf(9))
        cache.remove(a)
        assertNull(cache.get(a))
        // A zero-length leftover (e.g. disk full) is treated as not cached.
        cache.put(b, byteArrayOf(1)); dir.listFiles()!!.first().writeBytes(ByteArray(0))
        assertNull(cache.get(b))
    }

    @Test
    fun unwritableFolder_failsQuietly(@TempDir root: File) {
        val blocker = File(root, "promo").apply { writeText("not a folder") }
        val cache = PromoImageCache(blocker)
        assertFalse(cache.put(a, byteArrayOf(1)))
        assertNull(cache.get(a))
    }
}
