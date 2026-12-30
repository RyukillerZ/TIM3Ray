package com.v2ray.ang.hotspot

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.hotspot.adb.AdbClient
import com.v2ray.ang.hotspot.adb.AdbKey
import com.v2ray.ang.hotspot.adb.AdbMdns
import com.v2ray.ang.hotspot.adb.AdbPairingClient
import com.v2ray.ang.hotspot.adb.MmkvAdbKeyStore
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The app side of the embedded starter: discovers the phone's own wireless-debugging port over mDNS,
 * connects to it as an ADB client with our own key, and runs the starter so the helper comes up as the
 * shell user. No separate Shizuku app. All calls are blocking; run them off the main thread.
 */
@RequiresApi(Build.VERSION_CODES.R)
object EmbeddedBootstrap {

    private const val TAG = "TIM3Embedded"
    private const val MDNS_TIMEOUT_MS = 15_000L
    private val key: AdbKey by lazy { AdbKey(MmkvAdbKeyStore(), "TIM3Ray") }

    sealed interface Result {
        data object Started : Result
        data object NeedsPairing : Result
        data class Failed(val detail: String) : Result
    }

    /** Pairs with the phone over the wireless-debugging pairing port using the six-digit [code]. */
    suspend fun pair(context: Context, code: String): Result = withContext(Dispatchers.IO) {
        val port = discover(context, AdbMdns.TLS_PAIRING) ?: return@withContext Result.Failed("no pairing service")
        try {
            AdbPairingClient("127.0.0.1", port, code, key).use { it.start() }
            Result.Started
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Hotspot: pairing failed (component=tim3-embedded)", e)
            Result.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** Connects and runs the starter. The helper's binder arrives via [TetherProvider]/[EmbeddedHelper]. */
    suspend fun start(context: Context): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val port = discover(app, AdbMdns.TLS_CONNECT) ?: return@withContext Result.NeedsPairing
        EmbeddedHelper.clear()
        try {
            AdbClient("127.0.0.1", port, key).use { client ->
                client.connect()
                val starter = app.applicationInfo.nativeLibraryDir + "/libtim3starter.so"
                val apk = app.applicationInfo.sourceDir
                val command = "$starter --apk=$apk --pkg=${app.packageName} --v=${BuildConfig.VERSION_CODE}"
                client.shellCommand(command) { line ->
                    LogUtil.i(AppConfig.TAG, "Hotspot starter: ${String(line).trim()} (component=tim3-embedded)")
                }
            }
            Result.Started
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Hotspot: embedded start failed (component=tim3-embedded)", e)
            // An auth failure means the saved key is no longer trusted: pair again.
            Result.NeedsPairing
        }
    }

    private suspend fun discover(context: Context, serviceType: String): Int? {
        val found = CompletableDeferred<Int>()
        val mdns = AdbMdns(context, serviceType, Observer { port -> if (port > 0 && !found.isCompleted) found.complete(port) })
        mdns.start()
        return try {
            withTimeoutOrNull(MDNS_TIMEOUT_MS) { found.await() }
        } finally {
            mdns.stop()
        }
    }
}
