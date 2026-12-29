package com.v2ray.ang.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.net.InetAddress

/**
 * One run of the hotspot, inside the helper process.
 *
 * Android routes the hotspot into a TUN of ours ([TestNetworks]) and [TetherEngine] carries it out over
 * the VPN or the phone's own network. Everything here waits for Android's callbacks; nothing polls, so
 * a hotspot with idle devices costs no work.
 *
 * [start] and [finish] run on [worker]; callbacks arrive on [events], which [start] never blocks.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class TetherSession(
    private val context: Context,
    private val mode: TetherMode,
    type: Int,
    private val idleLimitMs: Long,
    private val worker: Handler,
    private val events: Handler,
    private val onStatus: (TetherStatus) -> Unit,
) {
    private class Cancelled : Exception("stopped while starting")

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val tethering = Tethering(context, type) { events.post(it) }
    private val testNetworks = TestNetworks(context)
    private val life = Binder()

    private val lock = Object()

    // Guarded by lock; written by the callbacks.
    private var isHotspotKnown = false
    private var isHotspotOn = false
    private var upstream: Network? = null
    private var clients = 0
    private var ownNetwork: Network? = null
    private var isOwnLost = false
    private var outgoing: Network? = null
    private var lastError = 0

    @Volatile
    private var tun: TestTun? = null

    // Worker thread only.
    private var isHotspotRequested = false
    private var isStarted = false
    private var isFinished = false
    private var isIdleTimerSet = false
    private var carriedAtIdleStart = 0L
    private var published: TetherStatus? = null

    @Volatile
    private var isCancelled = false

    /** Set when another session takes over: this one still cleans up, but reports nothing more. */
    @Volatile
    var isSilent = false

    private val evaluation = Runnable { evaluate() }
    private val idleCheck = Runnable { checkIdle() }
    private val upstreamCheck = Runnable { checkUpstream() }

    /** From any thread: makes a [start] that is still waiting give up. */
    fun cancel() {
        isCancelled = true
        synchronized(lock) { lock.notifyAll() }
    }

    fun start() {
        publish(TetherStatus(TetherPhase.STARTING))
        try {
            bringUp()
            isStarted = true
            Log.i(TAG, "sharing ($mode) on ${tun?.name}")
            evaluate()
        } catch (_: Cancelled) {
            finish(TetherEnd.USER)
        } catch (e: Exception) {
            Log.e(TAG, "start failed ($mode)", e)
            finish(TetherEnd.FAILED, e.message ?: e.javaClass.simpleName)
        } catch (e: LinkageError) {
            Log.e(TAG, "start failed ($mode)", e)
            finish(TetherEnd.FAILED, e.toString())
        }
    }

    private fun bringUp() {
        followOutgoing()
        tethering.listen(tetherListener)
        await(FIRST_STATE_MS) { isHotspotKnown }
        // A hotspot that is already on keeps its present route, so it has to start again.
        if (synchronized(lock) { isHotspotOn }) {
            tethering.stop()
            check(await(HOTSPOT_STOP_MS) { !isHotspotOn }) { "the running hotspot did not stop" }
        }

        val made = testNetworks.createTun(InetAddress.getByName(TUN_ADDRESS), TUN_PREFIX)
        tun = made
        await(FIRST_STATE_MS) { outgoing != null }
        val dns = synchronized(lock) { outgoing }?.let { connectivity.getLinkProperties(it)?.dnsServers }
        // Requested before it exists: the request also keeps Android from dropping it as unused.
        val request = NetworkRequest.Builder().clearCapabilities().addTransportType(TRANSPORT_TEST).build()
        connectivity.requestNetwork(request, ownNetworkCallback, events)
        testNetworks.publish(made, TetherPolicy.dnsServers(dns.orEmpty()), life)
        check(await(NETWORK_MS) { ownNetwork != null }) { "the test network did not appear" }

        TetherEngine.start(made.descriptor.fd, MTU)
        synchronized(lock) { TetherEngine.use(outgoing?.networkHandle) }

        // Off first: tethering only looks again when the value changes, and a helper that was killed
        // may have left it on.
        tethering.preferTestNetworks(false)
        tethering.preferTestNetworks(true)
        isHotspotRequested = true
        repeat(ROUTE_TRIES) { attempt ->
            startHotspot()
            if (awaitOwnRoute()) return
            Log.w(TAG, "try ${attempt + 1}: ${describeRoute()}")
            tethering.stop()
            check(await(HOTSPOT_STOP_MS) { !isHotspotOn }) { "the hotspot did not stop for another try" }
        }
        error(describeRoute())
    }

    /**
     * Android picks the hotspot's route the moment it starts, and now and then before it has noticed our
     * network; it then stays with the phone's own connection. Only starting again makes it pick again,
     * and it must be soon: until then a device that joins would go around TIM3Ray.
     */
    private fun awaitOwnRoute(): Boolean {
        if (!await(HOTSPOT_START_MS) { isHotspotOn && upstream != null }) return false
        return await(ROUTE_SETTLE_MS) { isHotspotOn && upstream == ownNetwork }
    }

    private fun describeRoute() = synchronized(lock) {
        "hotspot on=$isHotspotOn, routed to $upstream instead of $ownNetwork, error=$lastError"
    }

    private fun startHotspot() {
        val problems = mutableListOf<String>()
        fun attempt(label: String, start: ((String?) -> Unit) -> Unit): Boolean {
            var result: String? = "no answer"
            var isAnswered = false
            val problem = try {
                start { answer -> synchronized(lock) { result = answer; isAnswered = true; lock.notifyAll() } }
                await(HOTSPOT_START_MS) { isAnswered }
                synchronized(lock) { result }
            } catch (e: Cancelled) {
                throw e
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            if (problem != null) problems += "$label: $problem"
            return problem == null
        }
        if (attempt("exempt") { tethering.start(isExempt = true, softApConfig = null, onResult = it) }) return
        if (attempt("plain") { tethering.start(isExempt = false, softApConfig = null, onResult = it) }) return
        val wider = runCatching { tethering.configWithTwoGhz() }.getOrNull()
        if (wider != null && attempt("2.4 GHz") { tethering.start(isExempt = true, softApConfig = wider, onResult = it) }) return
        if (attempt("wifi service") { it(if (tethering.startThroughWifi()) null else "refused") }) return
        error("the hotspot did not start (${problems.joinToString("; ")})")
    }

    private val tetherListener = object : Tethering.Listener {
        override fun onHotspotChanged(isOn: Boolean) = update { isHotspotKnown = true; isHotspotOn = isOn }
        override fun onUpstreamChanged(network: Network?) = update { upstream = network }
        override fun onClientsChanged(count: Int) = update { clients = count }
        override fun onError(code: Int) = update { lastError = code }
    }

    private val ownNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (linkProperties.interfaceName == tun?.name) update { ownNetwork = network }
        }

        override fun onLost(network: Network) = update { if (network == ownNetwork) isOwnLost = true }
    }

    /**
     * VPN mode follows the shell user's default network, which is the VPN exactly while one covers it.
     * Direct mode follows the best network that is not a VPN.
     */
    private fun followOutgoing() {
        when (mode) {
            TetherMode.VPN -> connectivity.registerDefaultNetworkCallback(outgoingCallback, events)
            TetherMode.DIRECT -> connectivity.registerBestMatchingNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                outgoingCallback,
                events,
            )
        }
    }

    private val outgoingCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            useOutgoing(network.takeIf { isVpn == (mode == TetherMode.VPN) })
        }

        override fun onLost(network: Network) = useOutgoing(null)
    }

    /** At once and on the callback's thread, so nothing leaves over a network that is no longer meant. */
    private fun useOutgoing(network: Network?) {
        val isChanged = synchronized(lock) {
            if (network == outgoing) return@synchronized false
            outgoing = network
            TetherEngine.use(network?.networkHandle)
            true
        }
        if (isChanged) {
            Log.i(TAG, "going out over ${network ?: "nothing"} ($mode)")
            update { }
        }
    }

    private fun update(change: () -> Unit) {
        synchronized(lock) {
            change()
            lock.notifyAll()
        }
        worker.removeCallbacks(evaluation)
        worker.post(evaluation)
    }

    private fun evaluate() {
        if (!isStarted || isFinished) return
        val (observation, isLost, count) = synchronized(lock) {
            Triple(
                TetherPolicy.Observation(
                    isHotspotOn = isHotspotOn,
                    own = ownNetwork?.networkHandle ?: 0,
                    upstream = upstream?.networkHandle,
                    hasOutgoing = outgoing != null,
                ),
                isOwnLost,
                clients,
            )
        }
        if (isLost && observation.isHotspotOn) return finish(TetherEnd.FAILED, "the test network was lost")
        when (val verdict = TetherPolicy.judge(observation)) {
            is TetherPolicy.Verdict.End -> finish(verdict.reason)
            is TetherPolicy.Verdict.UpstreamMissing -> {
                worker.removeCallbacks(upstreamCheck)
                worker.postDelayed(upstreamCheck, UPSTREAM_GRACE_MS)
            }

            is TetherPolicy.Verdict.Keep -> {
                worker.removeCallbacks(upstreamCheck)
                watchIdle(count)
                publish(TetherStatus(verdict.phase, clients = count))
            }
        }
    }

    private fun checkUpstream() {
        if (isStarted && !isFinished && synchronized(lock) { upstream == null }) {
            finish(TetherEnd.FAILED, "the hotspot lost its route")
        }
    }

    /** One timer while no device is connected, none otherwise. It does not wake a sleeping phone. */
    private fun watchIdle(count: Int) {
        if (count > 0) {
            worker.removeCallbacks(idleCheck)
            isIdleTimerSet = false
        } else if (!isIdleTimerSet) {
            isIdleTimerSet = true
            carriedAtIdleStart = carried()
            worker.postDelayed(idleCheck, idleLimitMs)
        }
    }

    private fun checkIdle() {
        isIdleTimerSet = false
        if (!isStarted || isFinished) return
        val count = synchronized(lock) { clients }
        if (TetherPolicy.isIdle(count, carriedAtIdleStart, carried())) finish(TetherEnd.IDLE) else watchIdle(count)
    }

    private fun carried() = TetherEngine.bytesUp() + TetherEngine.bytesDown()

    /** Turns everything off, the hotspot first, so the devices never fall through to the phone's data. */
    fun finish(end: TetherEnd, detail: String = "") {
        if (isFinished) return
        isFinished = true
        publish(TetherStatus(TetherPhase.STOPPING))
        listOf(evaluation, idleCheck, upstreamCheck).forEach(worker::removeCallbacks)

        val isOff = !isHotspotRequested || stopHotspot()
        step("clear the route preference") { if (isHotspotRequested) tethering.preferTestNetworks(false) }
        step("stop listening to tethering") { tethering.stopListening() }
        step("stop following networks") { connectivity.unregisterNetworkCallback(outgoingCallback) }
        step("stop the engine") { TetherEngine.stop() }
        step("release the test network") { if (tun != null) connectivity.unregisterNetworkCallback(ownNetworkCallback) }
        step("tear down the test network") { synchronized(lock) { ownNetwork }?.let(testNetworks::tearDown) }
        step("close the TUN") { tun?.descriptor?.close() }

        Log.i(TAG, "ended: $end $detail hotspotOff=$isOff")
        publish(TetherStatus(TetherPhase.OFF, if (isOff) end else TetherEnd.LEFT_ON, detail = detail))
    }

    private fun stopHotspot(): Boolean {
        repeat(STOP_TRIES) {
            step("stop the hotspot") { tethering.stop() }
            if (await(HOTSPOT_STOP_MS, isCancellable = false) { !isHotspotOn }) return true
        }
        return false
    }

    private fun step(what: String, run: () -> Unit) {
        try {
            run()
        } catch (e: Exception) {
            Log.w(TAG, "could not $what: ${e.message}")
        }
    }

    private fun await(timeoutMs: Long, isCancellable: Boolean = true, done: () -> Boolean): Boolean =
        synchronized(lock) {
            val end = SystemClock.elapsedRealtime() + timeoutMs
            while (!done()) {
                if (isCancellable && isCancelled) throw Cancelled()
                val left = end - SystemClock.elapsedRealtime()
                if (left <= 0) return@synchronized false
                lock.wait(left)
            }
            if (isCancellable && isCancelled) throw Cancelled()
            true
        }

    private fun publish(status: TetherStatus) {
        if (status == published) return
        published = status
        if (!isSilent) onStatus(status)
    }

    companion object {
        const val TAG = "TIM3Hotspot"

        /** From the block reserved for documentation (RFC 5737): it cannot clash with a real network. */
        private const val TUN_ADDRESS = "192.0.2.2"
        private const val TUN_PREFIX = 24
        private const val MTU = 1500

        /** NetworkCapabilities.TRANSPORT_TEST, hidden. */
        private const val TRANSPORT_TEST = 7

        private const val FIRST_STATE_MS = 2_000L
        private const val NETWORK_MS = 10_000L
        private const val HOTSPOT_START_MS = 15_000L
        private const val HOTSPOT_STOP_MS = 8_000L
        private const val ROUTE_SETTLE_MS = 1_000L
        private const val ROUTE_TRIES = 4
        private const val UPSTREAM_GRACE_MS = 10_000L
        private const val STOP_TRIES = 2
    }
}
