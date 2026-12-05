package com.v2ray.ang.handler

import java.io.File
import java.security.MessageDigest

/**
 * Keeps the current promo picture/GIF on disk, so showing the same promo again (frequency
 * "every", "daily", ...) does not download it again: less mobile data and less radio-on time.
 *
 * One file only: saving a new picture removes the previous one, so it never grows. The file name
 * is a hash of the URL. Pictures uploaded from the bot get a new, never-reused R2 link per upload,
 * so a cached file can be trusted for its link. Lives in the app's cache folder, which Android
 * may clear at any time; then the picture is simply downloaded again.
 *
 * Used only by [PromoManager] (which owns promo network and storage); a separate plain class so
 * the file handling can be tested without Android.
 */
class PromoImageCache(private val dir: File) {

    /** The cached bytes for [url], or null when not cached (or unreadable). */
    fun get(url: String): ByteArray? {
        val file = fileFor(url)
        return try {
            if (file.isFile && file.length() > 0) file.readBytes() else null
        } catch (_: Exception) {
            null
        }
    }

    /** Saves [bytes] for [url] and removes any other cached picture. False when it cannot be written. */
    fun put(url: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val target = fileFor(url)
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return false
            val tmp = File(dir, target.name + ".tmp")
            tmp.writeBytes(bytes)
            // Rename = the file appears complete or not at all, never half-written.
            if (!tmp.renameTo(target)) {
                tmp.delete()
                return false
            }
            dir.listFiles()?.forEach { if (it.name != target.name) it.delete() }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Removes the cached file for [url] (e.g. it turned out not to be a readable picture). */
    fun remove(url: String) {
        fileFor(url).delete()
    }

    private fun fileFor(url: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)
        return File(dir, "$hash.img")
    }
}
