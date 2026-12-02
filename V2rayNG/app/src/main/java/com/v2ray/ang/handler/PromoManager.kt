package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Fetches the current in-app promo and reports anonymous seen/close events, both to the owner's
 * Cloudflare Worker. Network work only; the show/hide decision lives in [PromoDecision] and the
 * UI state in the ViewModel. Reuses the install id from [StatsPinger] (no new identifier).
 */
object PromoManager {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** The current promo, or null when there is none, the file is empty, or anything fails. */
    fun fetch(): PromoConfig? {
        return try {
            val request = Request.Builder()
                .url(AppConfig.TIM3_PROMO_URL)
                .get()
                .header("Connection", "close")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string()?.takeIf { it.isNotBlank() } ?: return null
                JsonUtil.fromJson(body, PromoConfig::class.java)
            }
        } catch (e: Exception) {
            LogUtil.d(AppConfig.TAG, "PromoManager: fetch failed (component=tim3-promo): ${e.javaClass.simpleName}")
            null
        }
    }

    fun dismissedId(): String? = MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_PROMO_DISMISSED)

    fun setDismissed(id: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_PROMO_DISMISSED, id)
    }

    /** Fire-and-forget seen/close event. Failures are ignored; counting is best-effort. */
    fun sendEvent(promoId: String, type: String) {
        try {
            val url = PromoDecision.eventUrl(AppConfig.TIM3_EVENT_URL, StatsPinger.installId(), promoId, type)
            val request = Request.Builder().url(url).get().header("Connection", "close").build()
            client.newCall(request).execute().use { /* ignore body */ }
        } catch (e: Exception) {
            LogUtil.d(AppConfig.TAG, "PromoManager: event '$type' failed (component=tim3-promo): ${e.javaClass.simpleName}")
        }
    }
}
