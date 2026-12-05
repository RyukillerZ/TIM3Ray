package com.v2ray.ang.handler

import java.io.File
import java.security.MessageDigest

/**
 * Keeps the current promo picture/GIF on disk, so showing the same promo again (frequency
 * "every", "daily", ...) does not download it again: less mobile data and less radio-on time.
 *
 * One file only: storing a new picture removes the previous one, so it never grows. The file name
 * is a hash of the URL. Pictures uploaded from the bot get a new, never-reused R2 link per upload,
 * so a cached file can be trusted for its link. Lives in the app's cache folder, which Android
 * may clear at any time; then the picture is simply downloaded again.
 *
 * Used only by [PromoManager] (which owns promo network and storage); a separate plain class so
 * the file handling can be tested without Android.
 */
class PromoImageCache(private val dir: File) {

    /** The cached file for [url], or null when not cached. */
    fun get(url: String): File? = fileFor(url).takeIf { it.isFile && it.length() > 0 }

    /**
     * Lets [download] write the picture into a temporary file, then makes it the cached file for
     * [url] (a rename, so the file is complete or absent, never half-written) and removes any other
     * cached picture. Returns the cached file, or null when the download or the disk failed.
     */
    fun store(url: String, download: (File) -> Boolean): File? {
        val target = fileFor(url)
        val tmp = File(dir, target.name + ".tmp")
        return try {
            if (!dir.isDirectory && !dir.mkdirs()) return null
            tmp.delete()
            val ok = download(tmp)
            if (!ok || !tmp.isFile || tmp.length() == 0L || !tmp.renameTo(target)) {
                tmp.delete()
                return null
            }
            dir.listFiles()?.forEach { if (it.name != target.name) it.delete() }
            target
        } catch (_: Exception) {
            tmp.delete()
            null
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
