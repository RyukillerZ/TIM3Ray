package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import com.v2ray.ang.BuildConfig
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The hotspot helper: a small process that runs as the shell user, because apps may not control
 * tethering. TIM3Ray's own starter brings it up, or Shizuku. It exists only while sharing is on and ends
 * when TIM3Ray lets go or dies.
 */
@RequiresApi(Build.VERSION_CODES.R) // TetherService checks before it asks Shizuku for this
class TetherHelper(context: Context) : ITetherHelper.Stub() {

    /** For Shizuku versions that pass no context. */
    @Suppress("unused")
    constructor() : this(ShellContext.ofSystem())

    private val shell by lazy { ShellContext.from(context) }
    private val worker = Handler(HandlerThread("tether").apply { start() }.looper)
    private val events = Handler(HandlerThread("tether-events").apply { start() }.looper)

    /** Started by TIM3Ray's own starter through adb, not by Shizuku. */
    @Volatile
    private var isBuiltIn = false

    @Volatile
    private var isDebuggingKept = false

    @Volatile
    private var isDeveloperTurnedOff = false

    @Volatile
    private var isKeptOn = false

    @Volatile
    private var session: TetherSession? = null
    private var callback: ITetherCallback? = null

    /** Shizuku normally ends this process. If Shizuku itself is gone, nobody would: then it ends by itself. */
    private val leave = Runnable {
        Log.i(HELPER_LOG_TAG, "nothing left to do, leaving")
        exit()
    }
    private val onAppDeath = IBinder.DeathRecipient { Log.w(HELPER_LOG_TAG, "the app is gone"); destroy() }

    init {
        instance = this
        // Shizuku's own code ends this process when Shizuku stops, without calling destroy().
        Runtime.getRuntime().addShutdownHook(Thread { turnOff(TetherEnd.HELPER_LOST) })
    }

    /** The app may have given up waiting meanwhile: without a [start] this process leaves by itself. */
    internal fun markBuiltIn() {
        isBuiltIn = true
        leaveSoon()
    }

    /** Ends the session and waits for it. Never from the worker, which does the work. */
    private fun turnOff(end: TetherEnd) {
        val running = session ?: return
        if (running.isClosed) return
        running.cancel()
        val done = CountDownLatch(1)
        worker.post {
            running.finish(end)
            done.countDown()
        }
        done.await(DESTROY_MS, TimeUnit.MILLISECONDS)
    }

    override fun start(mode: Int, callback: ITetherCallback) {
        session?.let { it.isSilent = true; it.cancel() }
        worker.post {
            worker.removeCallbacks(leave)
            session?.finish(TetherEnd.USER)
            session = null
            follow(callback)
            val wanted = TetherMode.of(mode)
            if (wanted == null) {
                report(callback, TetherStatus(end = TetherEnd.FAILED, detail = "unknown mode $mode"))
                return@post
            }
            runCatching {
                TetherSession(shell, wanted, testValue(TYPE_PROPERTY)?.toInt() ?: TYPE_WIFI,
                    testValue(IDLE_PROPERTY) ?: TetherPolicy.IDLE_LIMIT_MS, isKeptOn, worker, events) { report(callback, it) }
            }.onFailure {
                Log.e(HELPER_LOG_TAG, "could not prepare a session", it)
                report(callback, TetherStatus(end = TetherEnd.FAILED, detail = it.message ?: it.javaClass.simpleName))
            }.onSuccess {
                session = it
                it.start()
            }
        }
    }

    override fun look(phoneNetwork: Long) {
        session?.look(phoneNetwork)
    }

    override fun atTheEnd(keepDebugging: Boolean, turnDeveloperOff: Boolean) {
        isDebuggingKept = keepDebugging
        isDeveloperTurnedOff = turnDeveloperOff
    }

    override fun withoutDevices(keepOn: Boolean) {
        isKeptOn = keepOn
        session?.keepOn(keepOn)
    }

    override fun stop() {
        session?.cancel()
        worker.post { session?.finish(TetherEnd.USER) }
    }

    override fun traffic(): LongArray = longArrayOf(TetherEngine.bytesUp(), TetherEngine.bytesDown())

    override fun cleanUp(): Boolean {
        val done = CountDownLatch(1)
        var isOff = false
        worker.post {
            isOff = runCatching { turnOffLeftover() }
                .onFailure { Log.e(HELPER_LOG_TAG, "clean up failed", it) }
                .getOrDefault(false)
            done.countDown()
            leaveSoon()
        }
        return done.await(CLEAN_UP_MS, TimeUnit.MILLISECONDS) && isOff
    }

    private fun turnOffLeftover(): Boolean {
        val off = CountDownLatch(1)
        val tethering = Tethering(shell, testValue(TYPE_PROPERTY)?.toInt() ?: TYPE_WIFI) { events.post(it) }
        tethering.listen(object : Tethering.Listener {
            override fun onHotspotChanged(isOn: Boolean) { if (!isOn) off.countDown() }
            override fun onUpstreamChanged(network: android.net.Network?) = Unit
            override fun onClientsChanged(count: Int) = Unit
            override fun onError(code: Int) = Unit
        })
        tethering.stop()
        val isOff = off.await(CLEAN_UP_MS / 2, TimeUnit.MILLISECONDS)
        tethering.preferTestNetworks(false)
        tethering.stopListening()
        runCatching { TetherSession.phoneTimer(tethering).restore() }
            .onFailure { Log.w(HELPER_LOG_TAG, "could not give the phone its own timer back", it) }
        return isOff
    }

    /** Shizuku calls this when the app lets go of the helper, exits or is updated. */
    override fun destroy() {
        turnOff(TetherEnd.USER)
        exit()
    }

    private fun exit(): Nothing {
        if (isBuiltIn && !isDebuggingKept) turnOffDebugging()
        exitProcess(0)
    }

    /**
     * The app does this too, but not when it was killed or updated while sharing, and on some phones it
     * may not. adbd ends this process along with itself, so USB debugging goes last.
     */
    private fun turnOffDebugging() {
        val developer = listOfNotNull(DebugSwitch.DEVELOPER.takeIf { isDeveloperTurnedOff })
        for (setting in developer + listOf(DebugSwitch.WIRELESS, Settings.Global.ADB_ENABLED)) {
            runCatching {
                ProcessBuilder("/system/bin/settings", "put", "global", setting, "0").start()
                    .waitFor(SETTING_MS, TimeUnit.MILLISECONDS)
            }.onFailure { Log.w(HELPER_LOG_TAG, "could not turn off $setting: ${it.message}") }
        }
    }

    private fun follow(next: ITetherCallback) {
        callback?.asBinder()?.let { runCatching { it.unlinkToDeath(onAppDeath, 0) } }
        callback = next
        runCatching { next.asBinder().linkToDeath(onAppDeath, 0) }
    }

    private fun leaveSoon() {
        worker.removeCallbacks(leave)
        worker.postDelayed(leave, LEAVE_AFTER_MS)
    }

    private fun report(to: ITetherCallback, status: TetherStatus) {
        if (status.phase == TetherPhase.OFF) leaveSoon()
        runCatching { to.onStatus(status.phase.code, status.end.code, status.clients, status.detail) }
            .onFailure { Log.w(HELPER_LOG_TAG, "could not report ${status.phase}: ${it.message}") }
    }

    /** Emulators have no Wi-Fi hotspot: their build may name another kind, and a shorter idle limit. */
    private fun testValue(property: String): Long? =
        if (BuildConfig.HOTSPOT_TEST) TestSwitches.read(property)?.toLongOrNull() else null

    private companion object {
        /** Keeps the object reachable: only the app's remote reference points at it otherwise. */
        @Suppress("unused")
        @SuppressLint("StaticFieldLeak")
        @JvmStatic
        var instance: TetherHelper? = null

        const val TYPE_WIFI = 0
        const val TYPE_PROPERTY = "debug.tim3.tether.type"
        const val IDLE_PROPERTY = "debug.tim3.tether.idle"
        const val CLEAN_UP_MS = 20_000L
        const val DESTROY_MS = 25_000L
        const val LEAVE_AFTER_MS = 30_000L
        const val SETTING_MS = 3_000L
    }
}
