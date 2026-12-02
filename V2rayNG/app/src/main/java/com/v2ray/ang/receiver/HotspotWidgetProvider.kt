package com.v2ray.ang.receiver

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * TIM3Ray "Hotspot" home-screen widget: one tap turns hotspot sharing (the proxy on the hotspot
 * address) on or off. It cannot switch Android's own Wi-Fi hotspot on; only system apps may.
 *
 * Runs in the :daemon process like [WidgetProvider], so [CoreServiceManager.isRunning] is accurate.
 * The VPN widget is a separate provider and is left as it was.
 */
class HotspotWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        render(context, appWidgetManager, appWidgetIds, SettingsManager.isProxySharing())
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            AppConfig.BROADCAST_ACTION_HOTSPOT_WIDGET_CLICK -> {
                val appContext = context.applicationContext
                // goAsync keeps the receiver alive until the toggle has been saved and applied.
                val pending = goAsync()
                toggleScope.launch {
                    try {
                        toggle(appContext)
                    } finally {
                        pending.finish()
                    }
                }
            }
            // VPN started or stopped: redraw so the widget follows the stored choice.
            AppConfig.BROADCAST_ACTION_ACTIVITY -> refresh(context)
        }
    }

    companion object {
        /** Process-lifetime scope for widget taps; each tap is bounded by its goAsync() result. */
        private val toggleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** A second tap waits for the first, so two quick taps cannot read the same old value. */
        private val toggleLock = Mutex()

        private suspend fun toggle(context: Context) = toggleLock.withLock {
            try {
                val step = HotspotWidgetLogic.onTap(
                    sharing = SettingsManager.isProxySharing(),
                    vpnRunning = CoreServiceManager.isRunning(),
                )
                SettingsManager.setProxySharing(step.sharing)
                withContext(Dispatchers.Main) {
                    refresh(context)
                    when (step.action) {
                        HotspotWidgetLogic.Action.START_VPN -> LauncherManager.startServiceFromToggle(context)
                        HotspotWidgetLogic.Action.RESTART_VPN -> LauncherManager.restartService(context)
                        HotspotWidgetLogic.Action.NONE -> Unit
                    }
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Hotspot widget: failed to toggle sharing (component=tim3-hotspot-widget)", e)
            }
        }

        /** Redraws every Hotspot widget from the stored sharing choice. Safe to call from any process. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, HotspotWidgetProvider::class.java))
            if (ids.isEmpty()) return
            render(context, manager, ids, SettingsManager.isProxySharing())
        }

        private fun render(context: Context, manager: AppWidgetManager, ids: IntArray, sharing: Boolean) {
            val views = RemoteViews(context.packageName, R.layout.widget_hotspot)
            val intent = Intent(context, HotspotWidgetProvider::class.java)
                .setAction(AppConfig.BROADCAST_ACTION_HOTSPOT_WIDGET_CLICK)
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                R.id.layout_hotspot,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.layout_hotspot, pendingIntent)
            views.setInt(
                R.id.layout_hotspot_background,
                "setBackgroundResource",
                if (sharing) R.drawable.ic_rounded_corner_active else R.drawable.ic_rounded_corner_inactive
            )
            views.setContentDescription(
                R.id.layout_hotspot,
                context.getString(if (sharing) R.string.tim3_widget_hotspot_on else R.string.tim3_widget_hotspot_off)
            )
            for (id in ids) manager.updateAppWidget(id, views)
        }
    }
}
