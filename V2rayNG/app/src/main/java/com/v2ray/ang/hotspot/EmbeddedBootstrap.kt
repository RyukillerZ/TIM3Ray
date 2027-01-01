package com.v2ray.ang.hotspot

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.hotspot.adb.AdbClient
import com.v2ray.ang.hotspot.adb.AdbKey
import com.v2ray.ang.hotspot.adb.AdbMdns
import com.v2ray.ang.hotspot.adb.AdbPairingClient
import com.v2ray.ang.hotspot.adb.MmkvAdbKeyStore
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import javax.net.ssl.SSLException

/**
 * The app side of the built-in starter: talks to the phone's own adbd with TIM3Ray's own key and has it
 * run the starter, so that the hotspot helper comes up as the shell user. No separate Shizuku app.
 *
 * Wireless debugging is needed once to pair and once after each restart of the phone. Over it TIM3Ray
 * asks adbd to listen on a port of the phone itself, which works without any Wi-Fi until the next restart
 * and exists only while USB debugging is on ([DebugSwitch]). Blocking work runs on [Dispatchers.IO].
 */
@RequiresApi(Build.VERSION_CODES.R)
internal object EmbeddedBootstrap {

    /**
     * adbd offers no way to listen on 127.0.0.1 only (the shell user may not set service.adb.listen_addrs),
     * so the port exists no longer than the hotspot, and a computer still needs a key the user allowed.
     * Not adb's usual 5555, which scanners look for.
     */
    private const val PORT = 5588
    private val port: Int get() = TestSwitches.adbPort() ?: PORT
    private const val HOST = "127.0.0.1"
    private const val DISCOVER_MS = 15_000L
    private const val REACH_MS = 12_000L

    /** Where TIM3Ray could not turn debugging on, adbd answers at once or not at all. */
    private const val GLANCE_MS = 1_500L
    private const val GLANCE_WIRELESS_MS = 4_000L
    private const val RETRY_MS = 250L
    private const val AGAIN_MS = 1_500L
    private val key: AdbKey by lazy { AdbKey(MmkvAdbKeyStore(), "TIM3Ray") }

    sealed interface Result {
        data object Started : Result
        data object NeedsPairing : Result

        /** The phone was restarted (or never prepared): Wireless debugging has to be on, on a Wi-Fi. */
        data object NeedsWireless : Result

        /** Android does not let TIM3Ray turn USB debugging on: the user has to. No Wi-Fi needed. */
        data object NeedsDebugging : Result
        data class Failed(val detail: String) : Result
    }

    private class Stop(val result: Result) : Exception(result.toString())

    /** Pairs with the phone through its pairing dialog, which listens on [port] and shows [code]. */
    suspend fun pair(port: Int, code: String): Result = withContext(Dispatchers.IO) {
        guarded("pair") {
            if (!AdbPairingClient(HOST, port, code, key).use { it.start() }) throw IOException("wrong code")
        }
    }

    /**
     * Right after pairing, while Wireless debugging is on: later starts then need no Wi-Fi. Leaves debugging
     * off, unless [isSharing] or TIM3Ray would not be able to turn it on again for the hotspot.
     */
    suspend fun prepare(context: Context, isSharing: Boolean): Result = withContext(Dispatchers.IO) {
        guarded("prepare") {
            reach(context.applicationContext).use { client ->
                if (isSharing || DebugSwitch.isRefused()) return@use
                try {
                    client.shell(DebugSwitch.shellOff(context.applicationContext))
                } catch (_: IOException) {
                    // As it should be: adbd is gone.
                }
            }
        }
    }

    /** Runs the starter. The helper's binder arrives by itself, see [TetherProvider] and [EmbeddedHelper]. */
    suspend fun start(context: Context): Result = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        guarded("start") {
            try {
                runStarter(app)
            } catch (e: IOException) {
                if (!isCutOff(e)) throw e
                // adbd was switched on a moment ago and Android started it once more, which also ends what it ran.
                LogUtil.w(AppConfig.TAG, "Hotspot: adbd went away during the start, trying once more (component=tim3-embedded)", e)
                delay(AGAIN_MS)
                runStarter(app)
            }
        }
    }

    private suspend fun runStarter(app: Context) = reach(app).use { client ->
        val starter = app.applicationInfo.nativeLibraryDir + "/libtim3starter.so"
        val said = client.shell(
            "$starter --apk=${app.applicationInfo.sourceDir} --pkg=${app.packageName} --v=${BuildConfig.VERSION_CODE}"
        )
        LogUtil.i(AppConfig.TAG, "Hotspot starter: ${said.trim()} (component=tim3-embedded)")
        val problem = said.lineSequence().firstOrNull { it.startsWith("fatal:") }
        if (problem != null) throw IOException(problem.trim())
    }

    /** The connection ended under us, as opposed to an answer that says what is wrong. */
    internal fun isCutOff(e: IOException): Boolean = e is EOFException || (e is SocketException && e !is ConnectException)

    private suspend fun guarded(operation: String, run: suspend () -> Unit): Result = try {
        run()
        Result.Started
    } catch (e: CancellationException) {
        throw e
    } catch (e: Stop) {
        LogUtil.w(AppConfig.TAG, "Hotspot: $operation stopped: ${e.message} (component=tim3-embedded)")
        e.result
    } catch (e: Exception) {
        LogUtil.e(AppConfig.TAG, "Hotspot: $operation failed (component=tim3-embedded)", e)
        Result.Failed(e.message ?: e.javaClass.simpleName)
    }

    /** A connection to adbd that outlasts Wi-Fi, by the phone's own port if it is open already. */
    private suspend fun reach(app: Context): AdbClient {
        val isSwitchedOn = DebugSwitch.turnOn(app)
        val isPortSet = isPortSet(app)
        if (isPortSet) {
            reachPort(if (isSwitchedOn) REACH_MS else GLANCE_MS)?.let { return it }
            LogUtil.w(AppConfig.TAG, "Hotspot: no answer from the adb port, switched on=$isSwitchedOn (component=tim3-embedded)")
        }
        DebugSwitch.turnOnWireless(app)
        // The port only waits for USB debugging, which is less to ask of the user than Wi-Fi.
        val wireless = if (isPortSet && !isSwitchedOn) reachWireless(app, GLANCE_WIRELESS_MS, Result.NeedsDebugging)
        else reachWireless(app)
        try {
            wireless.shell("pm grant ${app.packageName} android.permission.WRITE_SECURE_SETTINGS")
            // From here on adbd must not depend on Wireless debugging, which ends with the Wi-Fi.
            // The shell user does it too: some phones do not let it hand on the right to.
            DebugSwitch.turnOn(app)
            wireless.shell("settings put global ${Settings.Global.ADB_ENABLED} 1")
            // adbd restarts with the port, which ends all it started: always before the helper.
            wireless.restartOnPort(port)
        } catch (e: Exception) {
            wireless.close()
            throw e
        }
        wireless.close()
        val own = reachPort(REACH_MS) ?: return reachWireless(app) // no port on this phone: Wi-Fi is needed each time
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_ADB_BOOT, DebugSwitch.bootCount(app))
        own.shell("settings put global ${DebugSwitch.WIRELESS} 0")
        return own
    }

    private suspend fun reachWireless(
        app: Context,
        limitMs: Long = DISCOVER_MS,
        otherwise: Result = Result.NeedsWireless,
    ): AdbClient {
        val wirelessPort = discover(app, AdbMdns.TLS_CONNECT, limitMs) ?: throw Stop(otherwise)
        val client = AdbClient(HOST, wirelessPort, key)
        try {
            client.connect()
            return client
        } catch (e: Exception) {
            client.close()
            // adbd closes on a key it does not know: never paired, or forgotten by the user or by Android.
            if (e is SSLException || e is EOFException) throw Stop(Result.NeedsPairing)
            throw e
        }
    }

    /** Waits for adbd, which takes a moment to come back. Null when nothing answers there. */
    private suspend fun reachPort(limitMs: Long): AdbClient? {
        val end = SystemClock.elapsedRealtime() + limitMs
        while (true) {
            val client = AdbClient(HOST, port, key)
            try {
                client.connect()
                return client
            } catch (e: Exception) {
                client.close()
                if (e !is IOException && e !is IllegalStateException) throw e
            }
            if (SystemClock.elapsedRealtime() > end) return null
            delay(RETRY_MS)
        }
    }

    private fun isPortSet(app: Context): Boolean {
        val boot = DebugSwitch.bootCount(app)
        return boot > 0 && MmkvManager.decodeSettingsInt(AppConfig.PREF_TIM3_ADB_BOOT, 0) == boot
    }

    private suspend fun discover(context: Context, serviceType: String, limitMs: Long): Int? {
        val found = CompletableDeferred<Int>()
        val mdns = AdbMdns(context, serviceType, Observer { port -> if (port > 0) found.complete(port) })
        mdns.start()
        return try {
            withTimeoutOrNull(limitMs) { found.await() }
        } finally {
            mdns.stop()
        }
    }
}
