package com.v2ray.ang.hotspot

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.TetherActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import android.app.NotificationManager as SystemNotificationManager

/**
 * Holds the hotspot helper while sharing is on and shows that it is. It does nothing between the
 * helper's reports: no timer, no wake lock, no updating numbers in the notification.
 *
 * All state is touched on the main thread only.
 */
class TetherService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mode: TetherMode? = null
    /** Also read by the callbacks of [networks]. */
    @Volatile
    private var helper: ITetherHelper? = null
    private var isBinding = false
    private var isEmbedded = false
    private var embedJob: Job? = null
    private var embedWait: Job? = null

    /** The helper died: the next one only has to turn the hotspot off. */
    private var isCleaningUp = false
    private var isEnded = false
    private var deadline: Job? = null
    private var networks: TetherNetworks? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, notification(TetherCenter.sharing.value.status))
        if (isEnded) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_START -> {
                isEmbedded = intent.getBooleanExtra(EXTRA_EMBEDDED, false)
                TetherMode.of(intent.getIntExtra(EXTRA_MODE, 0))?.let(::startSharing) ?: endIfUnused()
            }
            ACTION_STOP -> stopSharing()
            else -> endIfUnused()
        }
        return START_NOT_STICKY
    }


    private fun endIfUnused() {
        if (mode == null) end(TetherStatus())
    }

    private fun startSharing(wanted: TetherMode) {
        val now = TetherCenter.sharing.value.status.phase
        if (isCleaningUp || now == TetherPhase.STOPPING || (wanted == mode && now.isRunning)) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return end(TetherStatus(end = TetherEnd.FAILED, detail = "needs Android 11"))
        }
        mode = wanted
        notifications().cancel(END_NOTIFICATION_ID)
        show(TetherStatus(TetherPhase.STARTING))
        val ready = helper
        if (ready != null) ask(ready, wanted) else bindHelper()
    }

    private fun stopSharing() {
        if (isCleaningUp) return
        val running = helper
        if (mode == null || running == null) return end(TetherStatus(end = TetherEnd.USER))
        show(TetherStatus(TetherPhase.STOPPING))
        // Its last report ends the service. If none comes, the hotspot may still be on.
        limit(STOP_LIMIT_MS) { end(TetherStatus(end = TetherEnd.LEFT_ON, detail = "no answer to stop")) }
        try {
            running.stop()
        } catch (e: Exception) {
            onHelperLost(e.toString())
        }
    }

    private fun bindHelper() {
        isBinding = true
        if (isEmbedded) bindEmbedded() else bindShizuku()
    }

    private fun bindShizuku() {
        limit(BIND_LIMIT_MS) { endUnbound("Shizuku did not start the helper") }
        try {
            Shizuku.bindUserService(helperArgs(), connection)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Hotspot: Shizuku refused the helper (component=tim3-tether)", e)
            endUnbound(e.message ?: e.javaClass.simpleName)
        }
    }

    /** The built-in starter: the helper comes up as the shell user and hands its binder to TetherProvider. */
    private fun bindEmbedded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return endUnbound("needs Android 11")
        limit(EMBED_LIMIT_MS) { endUnbound("the built-in starter did not bring the helper up") }
        embedJob?.cancel()
        embedWait?.cancel()
        EmbeddedHelper.clear()
        embedWait = scope.launch {
            val binder = EmbeddedHelper.binders.first()
            embedJob?.cancel()
            onHelper(binder)
        }
        embedJob = scope.launch {
            var result = EmbeddedBootstrap.start(applicationContext)
            // A process that Android ended before it could report would leave the hotspot as it was.
            repeat(START_TRIES - 1) {
                if (result != EmbeddedBootstrap.Result.Started) return@repeat
                delay(HANDOVER_MS) // embedWait cancels this as soon as the helper reports
                LogUtil.w(AppConfig.TAG, "Hotspot: no word from the helper, starting it again (component=tim3-tether)")
                result = EmbeddedBootstrap.start(applicationContext)
            }
            when (val ended = result) {
                EmbeddedBootstrap.Result.Started -> Unit
                EmbeddedBootstrap.Result.NeedsWireless -> endUnbound("wireless debugging is off", TetherEnd.NEEDS_WIRELESS)
                EmbeddedBootstrap.Result.NeedsDebugging -> endUnbound("USB debugging is off", TetherEnd.NEEDS_DEBUGGING)
                EmbeddedBootstrap.Result.NeedsPairing -> {
                    MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_PAIRED, false)
                    PairingCenter.publish(PairingState.OFF)
                    endUnbound("not paired", TetherEnd.NEEDS_PAIRING)
                }

                is EmbeddedBootstrap.Result.Failed -> endUnbound(ended.detail)
            }
        }
    }

    private fun endUnbound(detail: String, reason: TetherEnd = TetherEnd.FAILED) {
        if (!isBinding) return
        isBinding = false
        if (!isCleaningUp) return end(TetherStatus(end = reason, detail = detail))
        // No helper to ask. The one that ended may still have turned the hotspot off: look for a while.
        deadline?.cancel()
        deadline = scope.launch {
            repeat(LOOK_TRIES) {
                if (!isAnyHotspotOn()) return@launch end(TetherStatus(end = TetherEnd.HELPER_LOST))
                delay(LOOK_EVERY_MS)
            }
            end(TetherStatus(end = TetherEnd.LEFT_ON, detail = detail))
        }
    }

    /** Android's last tethering broadcast, which every app may read. */
    private fun isAnyHotspotOn(): Boolean {
        val state = ContextCompat.registerReceiver(
            this, null, IntentFilter(ACTION_TETHER_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        return !state?.getStringArrayListExtra(EXTRA_ACTIVE_TETHER).isNullOrEmpty()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            scope.launch { onHelper(service) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            scope.launch { onHelperLost("disconnected") }
        }
    }

    private fun onHelper(service: IBinder?) {
        if (isEnded || !isBinding || service == null || !service.pingBinder()) return
        isBinding = false
        deadline?.cancel()
        val ready = ITetherHelper.Stub.asInterface(service)
        if (isCleaningUp) {
            cleanUp(ready)
            return
        }
        helper = ready
        TetherCenter.attach(ready)
        if (isEmbedded) runCatching { ready.atTheEnd(DebugSwitch.isKept(), DebugSwitch.turnsDeveloperOff(this)) }
        runCatching { ready.withoutDevices(TetherCenter.isKeptOn()) }
        try {
            service.linkToDeath({ scope.launch { onHelperLost("died") } }, 0)
        } catch (e: Exception) {
            return onHelperLost(e.toString())
        }
        mode?.let {
            followNetworks(it)
            ask(ready, it)
        }
    }

    /** The helper may hear of network changes late, see [TetherNetworks]. */
    private fun followNetworks(mode: TetherMode) {
        networks?.stop()
        networks = TetherNetworks(this, mode) { phoneNetwork ->
            tellHelper(phoneNetwork)
            // A VPN may be announced a moment before the helper is moved to it.
            if (mode == TetherMode.VPN) scope.launch {
                delay(SETTLE_MS)
                tellHelper(phoneNetwork)
            }
        }.also { it.follow() }
    }

    /** One-way, so it does not wait for the helper. A dead one is noticed by its death link. */
    private fun tellHelper(phoneNetwork: Long) {
        runCatching { helper?.look(phoneNetwork) }
    }

    private fun ask(ready: ITetherHelper, wanted: TetherMode) {
        // The helper has limits of its own for each step; this one is for a helper that hangs.
        limit(START_LIMIT_MS) { end(TetherStatus(end = TetherEnd.LEFT_ON, detail = "no answer to start")) }
        try {
            ready.start(wanted.code, callback)
        } catch (e: Exception) {
            onHelperLost(e.toString())
        }
    }

    private val callback = object : ITetherCallback.Stub() {
        override fun onStatus(phase: Int, end: Int, clients: Int, detail: String?) {
            val status = TetherStatus(TetherPhase.of(phase), TetherEnd.of(end), clients, detail.orEmpty())
            scope.launch { onReport(status) }
        }
    }

    private fun onReport(status: TetherStatus) {
        if (isEnded || isCleaningUp) return
        when (status.phase) {
            TetherPhase.OFF -> end(status)
            TetherPhase.STARTING, TetherPhase.STOPPING -> show(status)
            TetherPhase.ON, TetherPhase.WAITING -> {
                deadline?.cancel()
                show(status)
            }
        }
    }

    /** The hotspot may still be on, now without the VPN: a new helper turns it off. */
    private fun onHelperLost(why: String) {
        if (isEnded || isCleaningUp || helper == null) return
        LogUtil.e(AppConfig.TAG, "Hotspot: the helper ended by itself: $why (component=tim3-tether)")
        helper = null
        TetherCenter.attach(null)
        isCleaningUp = true
        show(TetherStatus(TetherPhase.STOPPING))
        unbind()
        bindHelper()
    }

    private fun cleanUp(ready: ITetherHelper) {
        limit(CLEAN_UP_LIMIT_MS) { end(TetherStatus(end = TetherEnd.LEFT_ON, detail = "no answer to clean up")) }
        scope.launch {
            val isOff = withContext(Dispatchers.IO) { runCatching { ready.cleanUp() }.getOrDefault(false) }
            end(TetherStatus(end = if (isOff) TetherEnd.HELPER_LOST else TetherEnd.LEFT_ON))
        }
    }

    private fun limit(ms: Long, onLate: () -> Unit) {
        deadline?.cancel()
        deadline = scope.launch {
            delay(ms)
            onLate()
        }
    }

    private fun show(status: TetherStatus) {
        TetherCenter.publish(TetherCenter.Sharing(mode, status))
        notifications().notify(NOTIFICATION_ID, notification(status))
    }

    private fun end(status: TetherStatus) {
        if (isEnded) return
        isEnded = true
        deadline?.cancel()
        LogUtil.i(AppConfig.TAG, "Hotspot: sharing ended (${status.end}) ${status.detail} (component=tim3-tether)")
        val running = letGo()
        if (!isEmbedded) return finish(status)
        if (mode != null) show(TetherStatus(TetherPhase.STOPPING))
        scope.launch {
            leaveBuiltIn(applicationContext, running)
            finish(status)
        }
    }

    private fun finish(status: TetherStatus) {
        TetherCenter.publish(TetherCenter.Sharing(mode, status))
        stopForeground(STOP_FOREGROUND_REMOVE)
        // The user is not looking at the screen when these happen, and each needs a look.
        val notice = TetherText.endNotice(status.end)
        if (notice != null) {
            val text = AppLocaleManager.localizedContext(this).getString(notice)
            notifications().notify(END_NOTIFICATION_ID, builder(text).setAutoCancel(true).build())
        }
        stopSelf()
    }

    /** @return the helper that was held; the built-in one still has to be told to go. */
    private fun letGo(): ITetherHelper? {
        val running = helper
        helper = null
        TetherCenter.attach(null)
        networks?.let { runCatching { it.stop() } }
        networks = null
        unbind()
        return running
    }

    private fun unbind() {
        embedJob?.cancel()
        embedJob = null
        embedWait?.cancel()
        embedWait = null
        if (isEmbedded) return EmbeddedHelper.clear()
        try {
            // The first call ends the helper, the second lets go of this connection object.
            Shizuku.unbindUserService(helperArgs(), connection, true)
            Shizuku.unbindUserService(helperArgs(), connection, false)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Hotspot: could not release the helper (component=tim3-tether)", e)
        }
    }

    override fun onDestroy() {
        if (!isEnded) {
            isEnded = true
            val running = letGo()
            // Outlives the service on purpose: a hotspot and USB debugging left on are worse. It is short.
            if (isEmbedded) CoroutineScope(NonCancellable).launch { leaveBuiltIn(applicationContext, running) }
            TetherCenter.publish(TetherCenter.Sharing(mode, TetherStatus(end = TetherEnd.USER)))
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun helperArgs() =
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, TetherHelper::class.java.name))
            .daemon(false)
            .tag("hotspot") // the class name changes with every obfuscated build
            .processNameSuffix("hotspot")
            .debuggable(false)
            .version(BuildConfig.VERSION_CODE)

    private fun notification(status: TetherStatus): Notification {
        val stop = PendingIntent.getService(this, 0, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val text = TetherText.line(AppLocaleManager.localizedContext(this), mode, status)
        return builder(text)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, AppLocaleManager.localizedContext(this).getString(R.string.tim3_tether_stop), stop)
            .build()
    }

    private fun builder(text: String): NotificationCompat.Builder {
        NotificationHelper.ensureNotificationChannel(
            this, CHANNEL_ID, R.string.tim3_tether_channel, SystemNotificationManager.IMPORTANCE_LOW
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, TetherActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tim3_hotspot_24dp)
            .setContentTitle(AppLocaleManager.localizedContext(this).getString(R.string.tim3_tether_notification_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
    }

    private fun notifications() = getSystemService(SystemNotificationManager::class.java)

    companion object {
        /** The helper turns the hotspot off if it is still on and leaves; only then USB debugging goes off. */
        private suspend fun leaveBuiltIn(context: Context, helper: ITetherHelper?) =
            withContext(Dispatchers.IO + NonCancellable) {
                runCatching { helper?.destroy() } // throws as the process ends
                if (!DebugSwitch.isKept()) DebugSwitch.turnOff(context)
            }

        private const val ACTION_START = "com.v2ray.ang.hotspot.START"
        private const val ACTION_STOP = "com.v2ray.ang.hotspot.STOP"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_EMBEDDED = "embedded"
        private const val CHANNEL_ID = "TIM3_TETHER_CH_V1"
        private const val NOTIFICATION_ID = 22
        private const val END_NOTIFICATION_ID = 23

        /** Hidden constants of ConnectivityManager; the values are stable platform strings. */
        private const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
        private const val EXTRA_ACTIVE_TETHER = "tetherArray"
        private const val LOOK_TRIES = 15
        private const val LOOK_EVERY_MS = 1_000L

        private const val BIND_LIMIT_MS = 30_000L
        private const val START_LIMIT_MS = 120_000L
        private const val STOP_LIMIT_MS = 40_000L
        private const val CLEAN_UP_LIMIT_MS = 30_000L
        private const val EMBED_LIMIT_MS = 90_000L
        private const val SETTLE_MS = 1_000L
        private const val HANDOVER_MS = 12_000L
        private const val START_TRIES = 3

        private fun intent(context: Context, action: String) =
            Intent(context, TetherService::class.java).setAction(action)

        fun start(context: Context, mode: TetherMode, embedded: Boolean) =
            ContextCompat.startForegroundService(
                context,
                intent(context, ACTION_START).putExtra(EXTRA_MODE, mode.code).putExtra(EXTRA_EMBEDDED, embedded)
            )

        fun stop(context: Context) {
            context.startService(intent(context, ACTION_STOP))
        }
    }
}
