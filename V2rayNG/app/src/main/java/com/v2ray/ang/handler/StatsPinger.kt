package com.v2ray.ang.handler

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * TIM3Ray anonymous phone counter. Once a day the app sends one id per phone to
 * [AppConfig.TIM3_STATS_URL] so the owner can count phones that use the app. No personal data,
 * no location, no "online" state.
 *
 * The id is a salted one-way hash of ANDROID_ID ([StatsPing.deviceIdFrom]), so reinstalling the app
 * on the same phone keeps the same id instead of counting as a new install. A phone without a
 * usable ANDROID_ID falls back to a random id kept in app storage. The x86 CI test emulators never
 * report anything.
 *
 * Scheduled through WorkManager (network-constrained, ~daily), so a failed or offline ping just
 * retries later and costs almost no battery.
 */
object StatsPinger {

    private const val WORK_NAME = "tim3_stats_ping"
    private const val MIGRATE_WORK_NAME = "tim3_stats_ping_migrate"
    private const val CONNECT_WORK_NAME = "tim3_stats_ping_connect"
    private const val INTERVAL_HOURS = 24L
    private const val TIMEOUT_MS = 15000

    /** The id to report, and the older random id still to be merged into it on the server. */
    data class Ids(val id: String, val prev: String?)

    /** True on an x86 primary ABI, i.e. the CI test emulators. */
    fun isEmulator(): Boolean = StatsPing.isEmulatorAbi(Build.SUPPORTED_ABIS?.firstOrNull())

    /** The id this phone reports (same one the promo events use). */
    fun installId(): String = ids().id

    fun ids(): Ids {
        val device = StatsPing.deviceIdFrom(androidId())
        val legacy = legacyId()
        if (device != null) return Ids(device, legacy?.takeIf { it != device })
        // No usable ANDROID_ID: keep using (or create) the stored random id; nothing to merge.
        return Ids(legacy ?: newStoredRandomId(), null)
    }

    private fun androidId(): String? = try {
        Settings.Secure.getString(AngApplication.application.contentResolver, Settings.Secure.ANDROID_ID)
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "StatsPinger: ANDROID_ID unavailable (component=tim3-stats)", e)
        null
    }

    /** The random per-install id used by earlier builds (also the fallback id). */
    private fun legacyId(): String? =
        MmkvManager.decodeSettingsString(AppConfig.PREF_TIM3_INSTALL_ID)?.takeIf { it.isNotEmpty() }

    private fun newStoredRandomId(): String {
        val id = UUID.randomUUID().toString().replace("-", "")
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_INSTALL_ID, id)
        return id
    }

    /**
     * Enqueues the daily ping. Safe to call on every launch — existing work is kept. When an
     * older random id still has to be merged, one extra ping runs as soon as there is network,
     * so an updated phone is not counted twice until tomorrow.
     */
    fun schedule(context: Context = AngApplication.application) {
        val wm = WorkManager.getInstance(context)
        if (isEmulator()) {
            wm.cancelUniqueWork(WORK_NAME)
            wm.cancelUniqueWork(MIGRATE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<PingTask>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(constraints)
            .addTag(WORK_NAME)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        if (ids().prev != null) {
            val once = OneTimeWorkRequestBuilder<PingTask>().setConstraints(constraints).build()
            wm.enqueueUniqueWork(MIGRATE_WORK_NAME, ExistingWorkPolicy.KEEP, once)
        }
    }

    /**
     * Called when the VPN is up (connect, or the app opened while connected). If this phone has not
     * been counted today, queue one ping now: the tunnel gives it internet, which the daily job
     * may lack on phones that only have internet through the VPN (it then keeps retrying with a
     * growing delay, so the phone was counted hours late). At most one request a day; the daily job
     * stays as the backup. Call off the main thread (reads storage).
     */
    fun pingIfDue(context: Context = AngApplication.application) {
        if (isEmulator()) return
        try {
            val today = StatsPing.epochDay(System.currentTimeMillis())
            val lastDay = MmkvManager.decodeSettingsLong(AppConfig.PREF_TIM3_LAST_PING_DAY, -1L)
            if (!StatsPing.shouldPingOnConnect(lastDay, today, ids().prev != null)) return
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val once = OneTimeWorkRequestBuilder<PingTask>().setConstraints(constraints).build()
            // REPLACE: an earlier connect ping still waiting out its retry delay runs now instead.
            WorkManager.getInstance(context).enqueueUniqueWork(CONNECT_WORK_NAME, ExistingWorkPolicy.REPLACE, once)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "StatsPinger: connect ping not queued (component=tim3-stats)", e)
        }
    }

    class PingTask(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
            if (isEmulator()) return@withContext Result.success()
            val ids = ids()
            val migrating = ids.prev != null
            val today = StatsPing.epochDay(System.currentTimeMillis())
            val lastDay = MmkvManager.decodeSettingsLong(AppConfig.PREF_TIM3_LAST_PING_DAY, -1L)
            if (!migrating && !StatsPing.shouldPing(lastDay, today)) return@withContext Result.success()

            val abi = Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown"
            val url = StatsPing.buildUrl(AppConfig.TIM3_STATS_URL, ids.id, BuildConfig.VERSION_NAME, abi, ids.prev)
            // Tunnel first, then direct: the app's own traffic is excluded from the VPN, so a
            // direct request alone may have no internet for users who only get it via the tunnel.
            val body = HttpUtil.getUrlContentPreferProxy(
                url = url,
                timeout = TIMEOUT_MS,
                httpPort = SettingsManager.getHttpPort(),
                proxyUsername = SettingsManager.getSocksUsername(),
                proxyPassword = SettingsManager.getSocksPassword(),
            )
            if (body != null) {
                MmkvManager.encodeSettings(AppConfig.PREF_TIM3_LAST_PING_DAY, today)
                // The server merged the old random id into the phone id: stop sending it.
                if (migrating) MmkvManager.encodeSettings(AppConfig.PREF_TIM3_INSTALL_ID, "")
                Result.success()
            } else {
                // Offline, blocked or server unhappy: retry on the next scheduled run.
                LogUtil.d(AppConfig.TAG, "StatsPinger: ping failed (component=tim3-stats)")
                Result.retry()
            }
        }
    }
}
