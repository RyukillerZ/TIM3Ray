package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.PromoConfig
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil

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
