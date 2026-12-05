package com.v2ray.ang.handler

import android.graphics.BitmapFactory
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.dto.PromoImage
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import java.io.File

/**
 * Fetches the current in-app promo and reports anonymous seen/close/click events, both to the
 * owner's Cloudflare Worker. Network work only; the show/hide decision lives in [PromoDecision]
 * and the UI state in the ViewModel. Reuses the install id from [StatsPinger] (no new identifier).
 *
 * Requests go through the local proxy inbound first ([HttpUtil.getUrlContentPreferProxy]): the
 * app's own traffic is excluded from the VPN, so a direct request may have no internet at all.
 */
object PromoManager {

    private const val TIMEOUT_MS = 8000
    private const val IMAGE_TIMEOUT_MS = 15000
    /** Whole download of the picture, per route; past it the popup opens and loads it by link. */
    private const val IMAGE_TOTAL_MS = 25_000L
    /** A promo poster/GIF above this size is not pre-downloaded (the bot's own upload limit). */
    private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    /** Folder under the app's cache dir holding the current promo picture (see [PromoImageCache]). */
    private const val IMAGE_CACHE_DIR = "tim3-promo"

    private fun get(url: String): String? = HttpUtil.getUrlContentPreferProxy(
        url = url,
        timeout = TIMEOUT_MS,
        httpPort = SettingsManager.getHttpPort(),
        proxyUsername = SettingsManager.getSocksUsername(),
        proxyPassword = SettingsManager.getSocksPassword(),
    )

    /** The current promo, or null when there is none, the file is empty, or anything fails. */
    fun fetch(): PromoConfig? {
        val body = get(AppConfig.TIM3_PROMO_URL)?.takeIf { it.isNotBlank() } ?: return null
        return JsonUtil.fromJsonSafe(body, PromoConfig::class.java)
    }

    /**
     * The promo picture/GIF: from the on-disk cache when this link was fetched before, otherwise
     * downloaded straight into the cache (tunnel first, like the promo itself). Reads only its size,
     * so the popup can open with it already in place. Null when it cannot be fetched in time, is too
     * big, or is not an image. The image loader's own network path would skip the tunnel.
     */
    fun fetchImage(url: String): PromoImage? {
        val cache = imageCache()
        cache.get(url)?.let { cached ->
            readImage(cached)?.let { return it }
            cache.remove(url) // not a readable picture any more: fetch it again
        }
        val file = cache.store(url) { tmp ->
            HttpUtil.getUrlToFilePreferProxy(
                url = url,
                timeout = IMAGE_TIMEOUT_MS,
                httpPort = SettingsManager.getHttpPort(),
                proxyUsername = SettingsManager.getSocksUsername(),
                proxyPassword = SettingsManager.getSocksPassword(),
                target = tmp,
                maxBytes = MAX_IMAGE_BYTES,
                totalTimeoutMs = IMAGE_TOTAL_MS,
            ) != null
        } ?: return null
        return readImage(file) ?: run {
            LogUtil.w(AppConfig.TAG, "PromoManager: promo image is not a readable picture (component=tim3-promo)")
            cache.remove(url)
            null
        }
    }

    /** Picture size without decoding the pixels; null when the file is not a readable picture. */
    private fun readImage(file: File): PromoImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return PromoImage(file, bounds.outWidth, bounds.outHeight)
    }

    private fun imageCache() = PromoImageCache(File(AngApplication.application.cacheDir, IMAGE_CACHE_DIR))

    fun dismissedId(): String? = MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_PROMO_DISMISSED)

    fun setDismissed(id: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_PROMO_DISMISSED, id)
    }

    /** The promo this phone showed last and when, or null if none yet. */
    fun lastShown(): PromoDecision.LastShown? {
        val id = MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_PROMO_LAST_ID)
            ?.takeIf { it.isNotBlank() } ?: return null
        val at = MmkvManager.decodeSettingsLong(AppConfig.PREF_TIM3_PROMO_LAST_AT, 0L)
        return PromoDecision.LastShown(id, at)
    }

    fun setLastShown(id: String, atMillis: Long) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_PROMO_LAST_ID, id)
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_PROMO_LAST_AT, atMillis)
    }

    /** Fire-and-forget seen/close/click event. Failures are ignored; counting is best-effort. */
    fun sendEvent(promoId: String, type: String) {
        // The x86 CI test emulators may show the popup, but must not count as real views.
        if (StatsPinger.isEmulator()) return
        val url = PromoDecision.eventUrl(AppConfig.TIM3_EVENT_URL, StatsPinger.installId(), promoId, type)
        if (get(url) == null) {
            LogUtil.d(AppConfig.TAG, "PromoManager: event '$type' failed (component=tim3-promo, promo=$promoId)")
        }
    }
}
