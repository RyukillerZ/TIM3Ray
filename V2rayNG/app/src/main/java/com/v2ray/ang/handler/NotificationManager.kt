package com.v2ray.ang.handler

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.ui.main.MainActivity
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_RESTART_V2RAY = 2
    private const val NOTIFICATION_ICON_THRESHOLD = 3000

    /** TIM3Ray teal, the same as the app's connect button. */
    private const val BRAND_COLOR = 0xFF1D9E75.toInt()

    /** Rounds closer together than this add nothing but work. */
    private const val MIN_QUERY_GAP_MS = 1000L

    /** Guards the builder and the traffic numbers: service callbacks and the speed loop both use them. */
    private val lock = Any()
    private val traffic = TrafficMeter()

    /** elapsedRealtime of the last traffic query and of the session start (0 = no session). */
    private var lastQueryTime = 0L
    private var sessionStart = 0L
    private var shownText = ""
    private var shownIcon = 0

    private var mBuilder: NotificationCompat.Builder? = null
    private var speedNotificationJob: Job? = null
    private var mNotificationManager: NotificationManager? = null

    /** Owns the speed-notification loop; its job is cancelled by [stopSpeedNotification] and [cancelNotification]. */
    private val speedScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * TIM3Ray: channel for the foreground notification. The hidden channel is a separate channel
     * because an app cannot block or lower a channel itself; the user switches that one off once,
     * and switching the option back posts on the normal channel again.
     */
    internal fun channelIdFor(hidden: Boolean): String =
        if (hidden) AppConfig.TIM3_HIDDEN_CHANNEL_ID else AppConfig.RAY_NG_CHANNEL_ID

    /**
     * TIM3Ray: a new VPN session starts (not a core reload inside one): the traffic totals and the
     * running time shown in the notification start from zero.
     */
    fun beginSession() = synchronized(lock) {
        traffic.reset()
        shownText = ""
        sessionStart = SystemClock.elapsedRealtime()
        lastQueryTime = sessionStart
    }

    /**
     * Starts the speed notification. Runs only with the screen on: the service stops it on screen
     * off and starts it again on screen on, so it never wakes the phone.
     */
    fun startSpeedNotification() {
        if (!isTrafficShown()) return
        if (speedNotificationJob != null || CoreServiceManager.isRunning() == false) return
        // A core reload (network change, auto-switch) with the screen off must not start the loop:
        // nobody sees it, and the next screen on starts it.
        val power = getService()?.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive == false) return

        speedNotificationJob = speedScope.launch {
            while (isActive) {
                val pause = updateSpeedNotificationOnce { isActive }
                delay(pause)
            }
        }
    }

    // TIM3Ray: a hidden notification is never seen, so do not poll traffic stats for it. Nor while the user saves battery.
    private fun isTrafficShown(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true && !SettingsManager.isNotificationHidden() &&
            !SettingsManager.isBatterySaverOn()

    /** TIM3Ray: the core is about to restart inside this session and its counters go back to zero; keep them. */
    fun keepTrafficBeforeReload() {
        if (!isTrafficShown()) return
        val sample = queryTraffic()
        synchronized(lock) {
            traffic.absorb(sample)
            lastQueryTime = SystemClock.elapsedRealtime()
        }
    }

    /**
     * Shows the notification.
     * @param currentConfig The current profile configuration.
     */
    fun showNotification(currentConfig: ProfileItem?) {
        val service = getService() ?: return

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)

        val stopV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        stopV2RayIntent.`package` = AppConfig.ANG_PACKAGE
        stopV2RayIntent.putExtra("key", AppConfig.MSG_STATE_STOP)
        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent, flags)

        val restartV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        restartV2RayIntent.`package` = AppConfig.ANG_PACKAGE
        restartV2RayIntent.putExtra("key", AppConfig.MSG_STATE_RESTART)
        val restartV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_RESTART_V2RAY, restartV2RayIntent, flags)

        val hidden = SettingsManager.isNotificationHidden()
        if (hidden) {
            // Nobody sees the speed line of a hidden notification; stop polling for it.
            speedNotificationJob?.cancel()
            speedNotificationJob = null
        }

        val channelId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                createNotificationChannel(hidden)
            } else {
                // If earlier version channel ID is not used
                // https://developer.android.com/reference/android/support/v4/app/NotificationCompat.Builder.html#NotificationCompat.Builder(android.content.Context)
                ""
            }

        val builder = NotificationCompat.Builder(service, channelId)
            .setColor(BRAND_COLOR)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(currentConfig?.remarks ?: service.getString(R.string.app_name))
            // Below Android 8 there are no channels; PRIORITY_MIN is what keeps the icon out of the status bar.
            .setPriority(if (hidden) NotificationCompat.PRIORITY_MIN else NotificationCompat.PRIORITY_LOW)
            .setVisibility(if (hidden) NotificationCompat.VISIBILITY_SECRET else NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_delete_24dp,
                service.getString(R.string.notification_action_stop_v2ray),
                stopV2RayPendingIntent
            )
            .addAction(
                R.drawable.ic_restore_24dp,
                service.getString(R.string.tim3_notification_action_restart),
                restartV2RayPendingIntent
            )

        val notification = synchronized(lock) {
            // The running time is drawn by Android itself: it costs the app no timer and no update.
            val since = sessionStart
            if (since > 0) {
                builder.setWhen(System.currentTimeMillis() - (SystemClock.elapsedRealtime() - since))
                    .setShowWhen(true)
                    .setUsesChronometer(true)
            } else {
                builder.setShowWhen(false)
            }
            // A reload inside a session keeps what was shown instead of blinking empty.
            if (shownText.isNotEmpty()) {
                builder.setContentText(shownText.lineSequence().first())
                    .setStyle(NotificationCompat.BigTextStyle().bigText(shownText))
            }
            shownIcon = R.drawable.ic_stat_name
            mBuilder = builder
            builder.build()
        }
        service.startForeground(NOTIFICATION_ID, notification)
    }

    /**
     * TIM3Ray: when the running connection began (wall clock), read from its notification, so it also
     * answers outside the VPN process. Null without a connection, or with its notification switched off.
     */
    fun connectedSince(context: Context): Long? {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        val shown = manager.activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }?.notification ?: return null
        return shown.`when`.takeIf { shown.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) }
    }

    /**
     * Fulfills or refreshes the foreground-service contract before a start command can
     * return early. A duplicate startForegroundService call still requires the service
     * to enter foreground state promptly, even when the core is already running.
     */
    fun ensureForeground() {
        val service = getService() ?: return
        val notification = synchronized(lock) { mBuilder?.build() }
        if (notification == null) showNotification(null) else service.startForeground(NOTIFICATION_ID, notification)
    }

    /**
     * Cancels the notification.
     */
    fun cancelNotification() {
        val service = getService() ?: return
        // First, so a speed round still running cannot post the notification again after its removal.
        speedNotificationJob?.cancel()
        speedNotificationJob = null
        synchronized(lock) {
            mBuilder = null
            sessionStart = 0L
            shownText = ""
        }
        service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        mNotificationManager = null
    }

    /** Stops the speed notification (screen off) and leaves the session totals instead of a stale speed. */
    fun stopSpeedNotification() {
        speedNotificationJob?.let {
            it.cancel()
            speedNotificationJob = null
            val service = getService() ?: return
            synchronized(lock) { post(totalsText(service), R.drawable.ic_stat_name) }
        }
    }

    /**
     * Creates a notification channel for Android O and above.
     * @return The channel ID.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel(hidden: Boolean): String {
        val channelId = channelIdFor(hidden)
        val service = getService() ?: return channelId
        ensureChannel(service, hidden)
        return channelId
    }

    /**
     * Creates the normal or the TIM3Ray hidden channel if missing. Both use IMPORTANCE_LOW: the
     * Android docs say IMPORTANCE_MIN on a foreground-service notification makes the system post a
     * louder "running in the background" notice instead, so hiding is done by the user switching
     * the hidden channel off. Android 13+ then lists the service only in the Task Manager.
     * Called from the UI process too, so the channel exists before its settings page is opened.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    fun ensureChannel(context: Context, hidden: Boolean) {
        NotificationHelper.ensureNotificationChannel(
            context = context,
            channelId = channelIdFor(hidden),
            channelNameRes = if (hidden) R.string.tim3_notification_channel_hidden else R.string.notification_channel_service,
            // Foreground-service notifications must remain visible; LOW is silent but valid.
            importance = NotificationManager.IMPORTANCE_LOW,
        ) {
            lightColor = Color.DKGRAY
            lockscreenVisibility = if (hidden) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PRIVATE
            if (hidden) setShowBadge(false)
        }
    }

    /** Posts [text] (first line collapsed, all of it expanded); nothing when it is already shown. Call with [lock] held. */
    private fun post(text: String, icon: Int) {
        val builder = mBuilder ?: return
        if (text == shownText && icon == shownIcon) return
        shownText = text
        shownIcon = icon
        builder.setSmallIcon(icon)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        getNotificationManager()?.notify(NOTIFICATION_ID, builder.build())
    }

    private fun totalsText(context: Context): String =
        if (!traffic.hasTotals) ""
        else context.getString(
            R.string.tim3_notification_used,
            TrafficMeter.totalLine(traffic.totalDown, traffic.totalUp)
        )

    /**
     * Gets the notification manager.
     * @return The notification manager.
     */
    private fun getNotificationManager(): NotificationManager? {
        if (mNotificationManager == null) {
            val service = getService() ?: return null
            mNotificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        }
        return mNotificationManager
    }

    /** Reads and resets the core's counters. */
    private fun queryTraffic(): TrafficMeter.Sample {
        var proxyUp = 0L
        var proxyDown = 0L
        var directUp = 0L
        var directDown = 0L
        CoreServiceManager.queryAllOutboundTrafficStats().forEach { stat ->
            val up = stat.direction == AppConfig.UPLINK
            if (!up && stat.direction != AppConfig.DOWNLINK) return@forEach
            when (stat.tag) {
                AppConfig.TAG_DIRECT -> if (up) directUp += stat.value else directDown += stat.value
                AppConfig.TAG_BLOCKED -> Unit
                // Every proxy outbound counts, including custom subscription tags.
                else -> if (up) proxyUp += stat.value else proxyDown += stat.value
            }
        }
        return TrafficMeter.Sample(proxyUp, proxyDown, directUp, directDown)
    }

    /**
     * One round of the speed loop: queries the counters and updates the notification if what it
     * says changed. [stillWanted] is checked right before posting, so a round that was running when
     * the screen went off or the VPN stopped does not post over it.
     * @return the pause before the next round.
     */
    private fun updateSpeedNotificationOnce(stillWanted: () -> Boolean): Long {
        val gap = SystemClock.elapsedRealtime() - synchronized(lock) { lastQueryTime }
        if (gap < MIN_QUERY_GAP_MS) return TrafficMeter.INTERVAL_MS
        val context = getService() ?: return TrafficMeter.INTERVAL_MS
        val sample = queryTraffic()
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            val reading = traffic.add(sample, now - lastQueryTime)
            lastQueryTime = now
            if (stillWanted()) post(trafficText(context, reading), iconFor(sample))
            return traffic.nextDelayMs()
        }
    }

    private fun trafficText(context: Context, reading: TrafficMeter.Reading): String {
        val vpn = reading.vpn ?: return totalsText(context)
        val lines = ArrayList<String>(3)
        lines += if (reading.quiet) context.getString(R.string.tim3_notification_idle) else TrafficMeter.speedLine(vpn)
        reading.direct?.let { lines += context.getString(R.string.tim3_notification_direct, TrafficMeter.speedLine(it)) }
        totalsText(context).takeIf { it.isNotEmpty() }?.let { lines += it }
        return lines.joinToString("\n")
    }

    private fun iconFor(sample: TrafficMeter.Sample): Int = when {
        sample.proxy < NOTIFICATION_ICON_THRESHOLD && sample.direct < NOTIFICATION_ICON_THRESHOLD -> R.drawable.ic_stat_name
        sample.proxy > sample.direct -> R.drawable.ic_stat_proxy
        else -> R.drawable.ic_stat_direct
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    private fun getService(): Service? {
        return CoreServiceManager.serviceControl?.get()?.getService()
    }

    /**
     * TIM3Ray: tells the user the hotspot address changed (see [HotspotAddressPolicy]). Tapping it
     * opens the hotspot screen with the new address and codes. A channel of its own at default
     * importance, so the user can switch just this notice off.
     */
    fun showHotspotAddressChanged(context: Context, address: String) {
        val localized = AppLocaleManager.localizedContext(context)
        NotificationHelper.ensureNotificationChannel(
            context = context,
            channelId = AppConfig.TIM3_HOTSPOT_ADDRESS_CHANNEL_ID,
            channelNameRes = R.string.tim3_hotspot_address_channel,
            importance = NotificationManager.IMPORTANCE_DEFAULT,
        )
        val open = Intent(context, com.v2ray.ang.ui.HotspotActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            AppConfig.TIM3_HOTSPOT_ADDRESS_NOTIFICATION_ID,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = localized.getString(R.string.tim3_hotspot_address_changed_text, address)
        val notification = NotificationCompat.Builder(context, AppConfig.TIM3_HOTSPOT_ADDRESS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(localized.getString(R.string.tim3_hotspot_address_changed_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(AppConfig.TIM3_HOTSPOT_ADDRESS_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            // Notifications not allowed (Android 13+ permission refused): the hotspot screen still shows the address.
            LogUtil.w(AppConfig.TAG, "Hotspot: could not post the address-changed notice (component=tim3-hotspot)", e)
        }
    }
}
