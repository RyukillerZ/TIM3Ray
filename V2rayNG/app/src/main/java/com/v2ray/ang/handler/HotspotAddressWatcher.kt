package com.v2ray.ang.handler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * TIM3Ray: notices when the hotspot address changes while hotspot sharing is on, so the user can
 * give devices the new address. Event-driven only: Android's tethering broadcast (sticky, so the
 * current state arrives at registration too); no polling, no timers while nothing changes.
 * Owned by the VPN session: [start] when sharing starts, [stop] when it stops or the VPN stops.
 */
object HotspotAddressWatcher {

    /**
     * ConnectivityManager.ACTION_TETHER_STATE_CHANGED and its EXTRA_ACTIVE_TETHER (the names of the
     * interfaces tethering now). Both are hidden constants; their values are stable platform strings.
     */
    private const val ACTION_TETHER_STATE_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"
    private const val EXTRA_ACTIVE_TETHER = "tetherArray"

    private var receiver: BroadcastReceiver? = null
    private var scope: CoroutineScope? = null
    private var lookup: Job? = null

    @Synchronized
    fun start(context: Context) {
        if (receiver != null) return
        val appContext = context.applicationContext
        val watcherScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tetherReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val active = intent?.getStringArrayListExtra(EXTRA_ACTIVE_TETHER).orEmpty()
                onTetherState(appContext, active)
            }
        }
        scope = watcherScope
        receiver = tetherReceiver
        try {
            ContextCompat.registerReceiver(appContext, tetherReceiver, IntentFilter(ACTION_TETHER_STATE_CHANGED), Utils.receiverFlags())
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Hotspot: could not watch the tethering state (component=tim3-hotspot)", e)
            receiver = null
            watcherScope.cancel()
            scope = null
        }
    }

    @Synchronized
    fun stop(context: Context) {
        val r = receiver ?: return
        receiver = null
        try {
            context.applicationContext.unregisterReceiver(r)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "Hotspot: could not stop watching the tethering state (component=tim3-hotspot)", e)
        }
        scope?.cancel()
        scope = null
        lookup = null
        HotspotNameResponder.stop()
    }

    @Synchronized
    private fun onTetherState(context: Context, active: List<String>) {
        lookup?.cancel()
        if (active.isEmpty()) {
            HotspotNameResponder.stop()
            return
        }
        val watcherScope = scope ?: return
        lookup = watcherScope.launch {
            // Android assigns the address a moment after tethering starts: look a few times, then stop.
            var waited = 0L
            for (at in HotspotAddressPolicy.RETRY_DELAYS_MS) {
                delay(at - waited)
                waited = at
                val (name, address) = addressOf(HotspotAddressPolicy.preferred(active)) ?: continue
                apply(context, address)
                answerForName(name, address)
                return@launch
            }
        }
    }

    private fun apply(context: Context, address: String) {
        if (!SettingsManager.isProxySharing()) return
        when (HotspotAddressPolicy.decide(SettingsManager.getHotspotLastAddress(), address)) {
            HotspotAddressPolicy.Action.NONE -> Unit
            HotspotAddressPolicy.Action.REMEMBER -> SettingsManager.setHotspotLastAddress(address)
            HotspotAddressPolicy.Action.NOTIFY -> {
                SettingsManager.setHotspotLastAddress(address)
                LogUtil.e(AppConfig.TAG, "Hotspot: address changed; devices need the new one (component=tim3-hotspot)")
                NotificationManager.showHotspotAddressChanged(context, address)
            }
        }
    }

    /** Gives the hotspot a name that stays the same when its address changes; stops with the watcher. */
    @Synchronized
    private fun answerForName(interfaceName: String, address: String) {
        if (receiver == null || !SettingsManager.isProxySharing()) return
        HotspotNameResponder.start(interfaceName, address) { message, error ->
            LogUtil.w(AppConfig.TAG, "Hotspot: $message (component=tim3-hotspot)", error)
        }
    }

    /** The first private IPv4 address of the first of [interfaces] that has one, with that interface's name. */
    private fun addressOf(interfaces: List<String>): Pair<String, String>? {
        for (name in interfaces) {
            val nif = try {
                NetworkInterface.getByName(name)
            } catch (_: Exception) {
                null
            } ?: continue
            val address = nif.inetAddresses.toList()
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
            if (!address.isNullOrBlank()) return name to address
        }
        return null
    }
}
