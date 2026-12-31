package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.ReconnectPolicy
import com.v2ray.ang.extension.delay
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Watches the network that carries the tunnel and reports topology changes.
 *
 * Cellular -> Wi-Fi is a make-before-break handover: the new network is announced while the old one
 * is still connected, so the socket to the server is never reset and the core keeps using a dead
 * connection. Deciding that a handover happened is what this class is for, acting on it is not.
 *
 * Only used from Android P and above, see CoreServiceManager.startNetworkMonitor().
 * [onHandover] is invoked on a background thread after the debounce window and may block.
 * [onRegained] (TIM3Ray) is invoked on the callback thread when the same network comes back after
 * it was lost; it must only schedule work, not block.
 */
class NetworkMonitor(
    private val connectivity: ConnectivityManager,
    private val onUnderlyingNetworksChanged: (Array<Network>?) -> Unit,
    private val onHandover: () -> Unit,
    private val onRegained: () -> Unit = {},
) {
    private companion object {
        const val HANDOVER_DEBOUNCE_MS = 1000L
    }

    @Volatile
    private var upstream: Network? = null
    private var handoverJob: Job? = null
    private var registered = false

    /** Owns the handover debounce job; cancelled by [unregister]. Instances are not reused. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** TIM3Ray: set when onLost reports the upstream, cleared when a network is available again. */
    @Volatile
    private var lostSinceAvailable = false

    /** TIM3Ray: the network Android was last told carries the tunnel. */
    @Volatile
    private var announced: Network? = null

    private fun announce(network: Network?) {
        announced = network
        onUnderlyingNetworksChanged(network?.let { arrayOf(it) })
    }

    /** TIM3Ray: the upstream network the tunnel runs over, null before the first one or after it is lost. */
    val upstreamNetwork: Network?
        get() = upstream.takeIf { hasUpstream }

    /** TIM3Ray: whether Android currently reports an upstream network for the tunnel. */
    @Volatile
    var hasUpstream: Boolean = false
        private set

    /**
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface:
     * https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    private val request by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
    }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val previous = upstream
            val event = ReconnectPolicy.classifyAvailable(previous, network, lostSinceAvailable)
            upstream = network
            lostSinceAvailable = false
            hasUpstream = true
            announce(network)
            when (event) {
                ReconnectPolicy.NetworkEvent.HANDOVER -> scheduleHandover(network)
                ReconnectPolicy.NetworkEvent.REGAINED -> {
                    LogUtil.i(AppConfig.TAG, "NetworkMonitor: Upstream $network is back")
                    onRegained()
                }

                ReconnectPolicy.NetworkEvent.INITIAL, ReconnectPolicy.NetworkEvent.UNCHANGED -> {}
            }
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (ReconnectPolicy.announcesAgain(announced, network, Build.VERSION.SDK_INT)) announce(network)
        }

        override fun onLost(network: Network) {
            if (network == upstream) {
                lostSinceAvailable = true
                hasUpstream = false
            }
            announce(null)
        }
    }

    /**
     * Starts watching. Safe to call more than once, only the first call registers.
     */
    fun register() {
        if (registered) return
        try {
            connectivity.requestNetwork(request, callback)
            registered = true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "NetworkMonitor: Failed to request network", e)
        }
    }

    /**
     * Stops watching and drops the tracked state. Safe to call more than once.
     */
    fun unregister() {
        handoverJob?.cancel()
        handoverJob = null
        scope.cancel()
        upstream = null
        announced = null
        hasUpstream = false
        if (!registered) return
        registered = false
        try {
            connectivity.unregisterNetworkCallback(callback)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "NetworkMonitor: Failed to unregister callback", e)
        }
    }

    private fun scheduleHandover(network: Network) {
        LogUtil.i(AppConfig.TAG, "NetworkMonitor: Upstream is now $network")
        handoverJob?.cancel()
        handoverJob = scope.launch {
            try {
                delay(HANDOVER_DEBOUNCE_MS)
                onHandover()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "NetworkMonitor: Failed to handle upstream change", e)
            }
        }
    }
}
