package com.v2ray.ang.hotspot

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.hotspot.adb.AdbMdns
import com.v2ray.ang.ui.TetherActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** How far the one-time setup of the built-in starter is. */
enum class PairingState {
    OFF,

    /** Waiting for the user to open Android's pairing dialog. */
    SEARCHING,

    /** The dialog is open: its code can be typed in the notification. */
    CODE_WANTED,
    WORKING,
    DONE,

    /** The code was wrong or came too late. Still searching: the next dialog has a new code. */
    WRONG_CODE,

    /** Nobody opened the dialog for a while. */
    TIMED_OUT,
}

/** What [PairingService] is doing, for the screens of the same process. */
internal object PairingCenter {
    private val _state = MutableStateFlow(PairingState.OFF)
    val state: StateFlow<PairingState> = _state.asStateFlow()

    fun publish(state: PairingState) {
        _state.value = state
    }
}

/**
 * The one-time setup. Android's pairing dialog closes, and its code changes, as soon as the user leaves
 * it for another app, so the code is typed in a notification instead. Runs only while the setup does.
 *
 * All state is touched on the main thread only.
 */
@RequiresApi(Build.VERSION_CODES.R) // the setup is only offered from Android 13 on
class PairingService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var search: AdbMdns? = null
    private var pairingPort: Int? = null
    private var limit: Job? = null
    private var work: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = PairingCenter.state.value
        startForeground(NOTIFICATION_ID, notification(state.takeIf { it != PairingState.OFF } ?: PairingState.SEARCHING))
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_CODE -> useCode(
                intent.getStringExtra(KEY_CODE)
                    ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString().orEmpty()
            )

            else -> finish(PairingState.OFF)
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        if (search != null) return
        show(PairingState.SEARCHING)
        search = AdbMdns(this, AdbMdns.TLS_PAIRING, Observer { port -> scope.launch { onDialog(port) } }).also { it.start() }
        limit = scope.launch {
            delay(LIMIT_MS)
            if (work?.isActive != true) finish(PairingState.TIMED_OUT)
        }
    }

    private fun onDialog(port: Int) {
        pairingPort = port.takeIf { it > 0 }
        if (work?.isActive == true) return
        if (pairingPort != null) show(PairingState.CODE_WANTED)
        else if (PairingCenter.state.value == PairingState.CODE_WANTED) show(PairingState.SEARCHING)
    }

    private fun useCode(typed: String) {
        val code = typed.filter { it.isDigit() }
        val port = pairingPort
        if (search == null) return finish(PairingState.OFF)
        if (work?.isActive == true) return
        if (port == null || code.length != CODE_LENGTH) return show(PairingState.WRONG_CODE)
        show(PairingState.WORKING)
        work = scope.launch {
            if (EmbeddedBootstrap.pair(port, code) != EmbeddedBootstrap.Result.Started) {
                show(PairingState.WRONG_CODE)
                return@launch
            }
            MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_PAIRED, true)
            MmkvManager.encodeSettings(AppConfig.PREF_TIM3_TETHER_EMBEDDED, true)
            // Paired is enough to go on; without this the first start just needs the Wi-Fi again.
            val prepared = EmbeddedBootstrap.prepare(applicationContext)
            LogUtil.i(AppConfig.TAG, "Hotspot: paired, prepared=$prepared (component=tim3-embedded)")
            if (!TetherCenter.sharing.value.status.phase.isRunning) DebugSwitch.turnOff(applicationContext)
            finish(PairingState.DONE)
        }
    }

    private fun show(state: PairingState) {
        PairingCenter.publish(state)
        notifications().notify(NOTIFICATION_ID, notification(state))
    }

    private fun finish(state: PairingState) {
        PairingCenter.publish(state)
        stopSearch()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (state == PairingState.DONE) notifications().notify(NOTIFICATION_ID, notification(state))
        stopSelf()
    }

    private fun stopSearch() {
        limit?.cancel()
        search?.let { running -> runCatching { running.stop() } }
        search = null
        pairingPort = null
    }

    override fun onDestroy() {
        stopSearch()
        scope.cancel()
        if (PairingCenter.state.value !in ENDED) PairingCenter.publish(PairingState.OFF)
        super.onDestroy()
    }

    private fun notification(state: PairingState): Notification {
        NotificationHelper.ensureNotificationChannel(
            this, CHANNEL_ID, R.string.tim3_pair_channel, NotificationManager.IMPORTANCE_HIGH
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, TetherActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tim3_hotspot_24dp)
            .setContentTitle(text(R.string.tim3_pair_title))
            .setContentText(text(stateText(state)))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text(stateText(state))))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (state == PairingState.DONE) return builder.setContentIntent(open).setAutoCancel(true).build()
        builder.setOngoing(true).setOnlyAlertOnce(state != PairingState.CODE_WANTED)
        if (state == PairingState.CODE_WANTED || state == PairingState.WRONG_CODE) builder.addAction(codeAction())
        if (state != PairingState.WORKING) builder.addAction(0, text(R.string.tim3_pair_cancel), servicePending(ACTION_CANCEL))
        return builder.build()
    }

    private fun codeAction(): NotificationCompat.Action {
        // Mutable: Android adds what the user typed.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val send = PendingIntent.getService(this, 1, intent(this, ACTION_CODE), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        return NotificationCompat.Action.Builder(0, text(R.string.tim3_pair_enter), send)
            .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel(text(R.string.tim3_tether_pair_code)).build())
            .build()
    }

    private fun servicePending(action: String) =
        PendingIntent.getService(this, 0, intent(this, action), PendingIntent.FLAG_IMMUTABLE)

    private fun text(@StringRes id: Int) = AppLocaleManager.localizedContext(this).getString(id)

    private fun notifications() = getSystemService(NotificationManager::class.java)

    companion object {
        const val CODE_LENGTH = 6
        private const val ACTION_START = "com.v2ray.ang.hotspot.pair.START"
        private const val ACTION_CODE = "com.v2ray.ang.hotspot.pair.CODE"
        private const val ACTION_CANCEL = "com.v2ray.ang.hotspot.pair.CANCEL"
        private const val KEY_CODE = "code"
        private const val CHANNEL_ID = "TIM3_PAIR_CH_V1"
        private const val NOTIFICATION_ID = 24
        private const val LIMIT_MS = 5 * 60_000L
        private val ENDED = setOf(PairingState.OFF, PairingState.DONE, PairingState.TIMED_OUT)

        private fun intent(context: Context, action: String) =
            Intent(context, PairingService::class.java).setAction(action)

        fun start(context: Context) = ContextCompat.startForegroundService(context, intent(context, ACTION_START))

        /** For phones where TIM3Ray may not show notifications: the code from the screen. */
        fun enter(context: Context, code: String) {
            context.startService(intent(context, ACTION_CODE).putExtra(KEY_CODE, code))
        }

        /** The words for a state, the same on the screen and in the notification. */
        @StringRes
        fun stateText(state: PairingState): Int = when (state) {
            PairingState.OFF, PairingState.SEARCHING -> R.string.tim3_pair_searching
            PairingState.CODE_WANTED -> R.string.tim3_pair_code_wanted
            PairingState.WORKING -> R.string.tim3_pair_working
            PairingState.DONE -> R.string.tim3_pair_done
            PairingState.WRONG_CODE -> R.string.tim3_pair_wrong
            PairingState.TIMED_OUT -> R.string.tim3_pair_timed_out
        }
    }
}
