package com.v2ray.ang.handler

import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.Tim3UpdateInfo
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * TIM3Ray: checks version.json on the owner's Worker (the GitHub repo is private, so the upstream
 * GitHub-releases check cannot work). The APK itself is downloaded from the owner's R2 bucket.
 * The request goes through the tunnel first, because the app's own traffic is excluded from the VPN.
 */
object UpdateCheckerManager {

    private const val TIMEOUT_MS = 8000

    suspend fun checkForUpdate(): CheckUpdateResult = withContext(Dispatchers.IO) {
        val response = HttpUtil.getUrlContentPreferProxy(
            url = AppConfig.TIM3_UPDATE_URL,
            timeout = TIMEOUT_MS,
            httpPort = SettingsManager.getHttpPort(),
            proxyUsername = SettingsManager.getSocksUsername(),
            proxyPassword = SettingsManager.getSocksPassword(),
        )?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Failed to get version.json")

        val info = JsonUtil.fromJsonSafe(response, Tim3UpdateInfo::class.java)
        val result = Tim3UpdateDecision.decide(
            info = info,
            currentVersion = BuildConfig.VERSION_NAME,
            abis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
        )
        LogUtil.i(
            AppConfig.TAG,
            "Update check: latest=${info?.version} current=${BuildConfig.VERSION_NAME} update=${result.hasUpdate}"
        )
        result
    }
}
