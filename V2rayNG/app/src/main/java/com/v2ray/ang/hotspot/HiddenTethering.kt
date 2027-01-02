package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.util.concurrent.Executor

/*
 * Android's own tethering and test-network interfaces, which are not in the SDK. Only the helper
 * process uses them: it runs as the shell user, which holds their permissions and is not subject to
 * the hidden-API block. Which calls to make, and in which order, follows Shizzi
 * (https://github.com/carlelieser/shizzi, MIT, see assets/licenses/hotspot.txt).
 */

/** Calls a method and lets its own exception through instead of the reflection wrapper. */
private fun Method.call(target: Any?, vararg args: Any?): Any? = try {
    invoke(target, *args)
} catch (e: InvocationTargetException) {
    throw e.targetException ?: e
}

/**
 * Reports the phone's own connection: the default network without any VPN, which is also what tethering
 * takes by itself. (The SDK's "best matching network" can be another one while two are connected.)
 */
@RequiresApi(Build.VERSION_CODES.R)
internal fun ConnectivityManager.followPhoneNetwork(callback: ConnectivityManager.NetworkCallback, handler: Handler) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        // Android 11 cannot name it. Asking for the internet without a VPN gives the best such network and
        // follows it. A request, unlike a listener, reports that one only. It keeps nothing awake: the
        // phone's own default request holds the same network.
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        return requestNetwork(request, callback, handler)
    }
    ConnectivityManager::class.java
        .getMethod("registerSystemDefaultNetworkCallback", ConnectivityManager.NetworkCallback::class.java, Handler::class.java)
        .call(this, callback, handler)
}

/** A TUN that Android made for us, and its name. */
internal class TestTun(val name: String, val descriptor: ParcelFileDescriptor)

/** android.net.TestNetworkManager: turns a TUN of ours into a network tethering can use. */
@RequiresApi(Build.VERSION_CODES.R)
@SuppressLint("PrivateApi", "WrongConstant")
internal class TestNetworks(context: Context) {

    private val manager = checkNotNull(context.getSystemService("test_network")) { "no test network service" }
    private val type = Class.forName("android.net.TestNetworkManager")

    fun createTun(address: InetAddress, prefixLength: Int): TestTun {
        val link = LinkAddress::class.java
            .getDeclaredConstructor(InetAddress::class.java, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .newInstance(address, prefixLength)
        // Newer hotspot modules take a Collection, older ones an array.
        val made = try {
            type.getMethod("createTunInterface", Collection::class.java).call(manager, listOf(link))
        } catch (_: NoSuchMethodException) {
            type.getMethod("createTunInterface", Array<LinkAddress>::class.java).call(manager, arrayOf(link))
        }
        checkNotNull(made) { "no TUN" }
        return TestTun(
            name = made.javaClass.getMethod("getInterfaceName").call(made) as String,
            descriptor = made.javaClass.getMethod("getFileDescriptor").call(made) as ParcelFileDescriptor,
        )
    }

    /** The network lives as long as [life]'s process, so it cannot outlast the helper. */
    fun publish(tun: TestTun, dns: List<InetAddress>, life: IBinder) {
        val properties = LinkProperties().apply {
            interfaceName = tun.name
            setDnsServers(dns)
        }
        type.getMethod("setupTestNetwork", LinkProperties::class.java, Boolean::class.javaPrimitiveType, IBinder::class.java)
            .call(manager, properties, true, life)
    }

    fun tearDown(network: Network) {
        type.getMethod("teardownTestNetwork", Network::class.java).call(manager, network)
    }
}

/** android.net.TetheringManager for one kind of hotspot ([type], 0 for Wi-Fi). */
@RequiresApi(Build.VERSION_CODES.R)
@SuppressLint("PrivateApi", "WrongConstant")
internal class Tethering(private val context: Context, private val type: Int, private val executor: Executor) {

    interface Listener {
        fun onHotspotChanged(isOn: Boolean)
        fun onUpstreamChanged(network: Network?)
        fun onClientsChanged(count: Int)
        fun onError(code: Int)
    }

    private val manager = checkNotNull(context.getSystemService("tethering")) { "no tethering service" }
    private val managerClass = Class.forName("android.net.TetheringManager")
    private val eventClass = Class.forName("android.net.TetheringManager\$TetheringEventCallback")
    private var registered: Any? = null

    fun listen(listener: Listener) {
        val events = proxy(eventClass) { name, args ->
            when (name) {
                "onTetheredInterfacesChanged" -> listener.onHotspotChanged(anyOfType(args?.firstOrNull()))
                "onUpstreamChanged" -> listener.onUpstreamChanged(args?.firstOrNull() as Network?)
                "onClientsChanged" -> listener.onClientsChanged(countOfType(args?.firstOrNull()))
                "onError" -> (args?.lastOrNull() as? Int)?.let(listener::onError)
            }
        }
        managerClass.getMethod("registerTetheringEventCallback", Executor::class.java, eventClass)
            .call(manager, executor, events)
        registered = events
    }

    fun stopListening() {
        val events = registered ?: return
        registered = null
        managerClass.getMethod("unregisterTetheringEventCallback", eventClass).call(manager, events)
    }

    /** Makes tethering choose our test network over the phone's own connection. */
    fun preferTestNetworks(prefer: Boolean) {
        managerClass.getMethod("setPreferTestNetworks", Boolean::class.javaPrimitiveType).call(manager, prefer)
    }

    fun stop() {
        managerClass.getMethod("stopTethering", Int::class.javaPrimitiveType).call(manager, type)
    }

    /** One way to ask for the hotspot; [onResult] gets null or what went wrong. */
    fun start(isExempt: Boolean, softApConfig: Any?, onResult: (String?) -> Unit) {
        val requestClass = Class.forName("android.net.TetheringManager\$TetheringRequest")
        val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
        val startClass = Class.forName("android.net.TetheringManager\$StartTetheringCallback")
        val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(type)
        if (isExempt) {
            builderClass.getMethod("setExemptFromEntitlementCheck", Boolean::class.javaPrimitiveType).call(builder, true)
        }
        if (softApConfig != null) {
            builderClass.getMethod("setSoftApConfiguration", softApConfig.javaClass).call(builder, softApConfig)
        }
        val callback = proxy(startClass) { name, args ->
            when (name) {
                "onTetheringStarted" -> onResult(null)
                "onTetheringFailed" -> onResult("tethering error ${args?.firstOrNull()}")
            }
        }
        managerClass.getMethod("startTethering", requestClass, Executor::class.java, startClass)
            .call(manager, builderClass.getMethod("build").call(builder), executor, callback)
    }

    /**
     * The saved hotspot settings with 2.4 GHz allowed as well, or null when they already allow it: some
     * phones refuse a 5 or 6 GHz-only hotspot while on Wi-Fi, and Android's settings fall back likewise.
     */
    fun configWithTwoGhz(): Any? {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) ?: return null
        val saved = wifi.javaClass.getMethod("getSoftApConfiguration").call(wifi) ?: return null
        val band = saved.javaClass.getMethod("getBand").call(saved) as Int
        if (band and BAND_2GHZ != 0) return null
        val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val builder = builderClass.getConstructor(saved.javaClass).newInstance(saved)
        builderClass.getMethod("setBand", Int::class.javaPrimitiveType).call(builder, band or BAND_2GHZ)
        return builderClass.getMethod("build").call(builder)
    }

    /** Whether Android turns off a hotspot without devices by itself; null when it does not say. */
    fun isPhoneTimerOn(): Boolean? = savedConfig()?.let { it.javaClass.getMethod("isAutoShutdownEnabled").call(it) as? Boolean }

    /** Name, password and the rest stay as they are. Also works while the hotspot is on. */
    fun setPhoneTimer(isOn: Boolean): Boolean {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) ?: return false
        val saved = savedConfig() ?: return false
        val builderClass = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
        val builder = builderClass.getConstructor(saved.javaClass).newInstance(saved)
        builderClass.getMethod("setAutoShutdownEnabled", Boolean::class.javaPrimitiveType).call(builder, isOn)
        return wifi.javaClass.getMethod("setSoftApConfiguration", saved.javaClass)
            .call(wifi, builderClass.getMethod("build").call(builder)) == true
    }

    private fun savedConfig(): Any? {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) ?: return null
        return wifi.javaClass.getMethod("getSoftApConfiguration").call(wifi)
    }

    /** The Wi-Fi service's own way to start the hotspot. @return whether it accepted. */
    fun startThroughWifi(): Boolean {
        val wifi = context.getSystemService(Context.WIFI_SERVICE) ?: return false
        val config = Class.forName("android.net.wifi.SoftApConfiguration")
        return wifi.javaClass.getMethod("startTetheredHotspot", config).call(wifi, null) == true
    }

    /** Interfaces come as TetheringInterface with a type; as plain names from old modules. */
    private fun anyOfType(interfaces: Any?): Boolean = (interfaces as? Collection<*>).orEmpty().any { item ->
        item is String || typeOf(item, "getType") == type
    }

    private fun countOfType(clients: Any?): Int = (clients as? Collection<*>).orEmpty().count { client ->
        typeOf(client, "getTetheringType") == type
    }

    private fun typeOf(item: Any?, getter: String): Int? =
        runCatching { item?.javaClass?.getMethod(getter)?.call(item) as? Int }.getOrNull()

    private fun proxy(callback: Class<*>, onCall: (String, Array<Any?>?) -> Unit): Any =
        Proxy.newProxyInstance(callback.classLoader, arrayOf(callback)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.firstOrNull()
                "toString" -> "TIM3Ray ${callback.simpleName}"
                else -> {
                    @Suppress("UNCHECKED_CAST")
                    onCall(method.name, args as Array<Any?>?)
                    null
                }
            }
        }

    private companion object {
        const val BAND_2GHZ = 1
    }
}
