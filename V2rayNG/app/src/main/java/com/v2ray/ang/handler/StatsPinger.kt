package com.v2ray.ang.handler

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * TIM3Ray anonymous install counter. Once a day the app sends its random per-install id to
 * [AppConfig.TIM3_STATS_URL] so the owner can count how many installs exist. No personal data,
 * no location, no "online" state — only a random id the install made up for itself.
 *
 * Scheduled through WorkManager (network-constrained, ~daily), so a failed or offline ping just
 * retries later and costs almost no battery.
 */
object StatsPinger {

    private const val WORK_NAME = "tim3_stats_ping"
    private const val INTERVAL_HOURS = 24L

    /** The random id for this install, created once and kept until the app is uninstalled. */
    fun installId(): String {
        MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_INSTALL_ID)?.let {
            if (it.isNotEmpty()) return it
        }
        val id = UUID.randomUUID().toString().replace("-", "")
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_INSTALL_ID, id)
        return id
    }

    /** Enqueues the daily ping. Safe to call on every launch — existing work is kept. */
    fun schedule(context: Context = AngApplication.application) {
        val request = PeriodicWorkRequestBuilder<PingTask>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .addTag(WORK_NAME)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    class PingTask(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            val today = StatsPing.epochDay(System.currentTimeMillis())
            val lastDay = MmkvManager.decodeSettingsLong(AppConfig.PREF_TIM3_LAST_PING_DAY, -1L)
            if (!StatsPing.shouldPing(lastDay, today)) return@withContext Result.success()

            val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown"
            val url = StatsPing.buildUrl(AppConfig.TIM3_STATS_URL, StatsPinger.installId(), BuildConfig.VERSION_NAME, abi)
            try {
                val client = OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()
                val request = Request.Builder().url(url).get().header("Connection", "close").build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_LAST_PING_DAY, today)
                        Result.success()
                    } else {
                        // Server reachable but unhappy; try again on the next cycle, do not loop now.
                        Result.success()
                    }
                }
            } catch (e: Exception) {
                // Offline or blocked: retry on the next scheduled run.
                LogUtil.d(AppConfig.TAG, "StatsPinger: ping failed (component=tim3-stats): ${e.javaClass.simpleName}")
                Result.retry()
            }
        }
    }
}
