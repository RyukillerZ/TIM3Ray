package com.v2ray.ang.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * Tells the hotspot helper when the VPN or the phone's own connection changes. The helper cannot rely on
 * noticing by itself (see [TetherSession.look]); [TetherService] is in the foreground, so it does at once.
 * Only the changes the mode depends on are followed, and nothing is polled.
 */
internal class TetherNetworks(context: Context, private val mode: TetherMode, private val onChange: (Long) -> Unit) {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Only touched by the callback, which Android calls on one thread. */
    private var phone = NONE

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val next = phoneNetwork(network)
            if (next != UNKNOWN) phone = next
            onChange(next)
        }

        override fun onLost(network: Network) {
            // Direct: a VPN that ends takes nothing away, and saying "none" would cut every connection.
            if (mode == TetherMode.VPN) return onChange(UNKNOWN)
            if (network.networkHandle == phone) onChange(NONE)
        }
    }

    fun follow() = when (mode) {
        TetherMode.VPN -> connectivity.registerNetworkCallback(
            NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .build(),
            callback,
        )
        // TIM3Ray is outside its own VPN, so its default network is the phone's own connection.
        TetherMode.DIRECT -> connectivity.registerDefaultNetworkCallback(callback)
    }

    fun stop() = connectivity.unregisterNetworkCallback(callback)

    /** Under another app's VPN the phone's own connection cannot be seen from here. */
    private fun phoneNetwork(network: Network): Long {
        if (mode == TetherMode.VPN) return UNKNOWN
        val isVpn = connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        return if (isVpn == false) network.networkHandle else UNKNOWN
    }

    companion object {
        const val NONE = 0L
        const val UNKNOWN = -1L
    }
}
