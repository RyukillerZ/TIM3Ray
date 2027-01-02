package com.v2ray.ang.hotspot

import android.annotation.SuppressLint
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
import java.io.File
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
@RequiresApi(Build.VERSION_CODES.R)
internal class TetherSession(
    private val context: Context,
    private val mode: TetherMode,
    type: Int,
    private val idleLimitMs: Long,
    isKeptOn: Boolean,
    private val worker: Handler,
    private val events: Handler,
    private val onStatus: (TetherStatus) -> Unit,
) {
    private class Cancelled : Exception("stopped while starting")

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val tethering = Tethering(context, type) { events.post(it) }
    private val testNetworks = TestNetworks(context)
    private val phoneTimer = phoneTimer(tethering)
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

    /** Direct: the app follows the phone's connection, so late callbacks no longer count. */
    @Volatile
    private var isToldByApp = false

    @Volatile
    private var tun: TestTun? = null

    // Worker thread only.
    private var isOwnRequested = false
    private var takenInstead: Network? = null
    private var isHotspotRequested = false
    private var isStarted = false
    private var isFinished = false
    private var isIdleTimerSet = false
    private var carriedAtIdleStart = 0L
    private var isKeptOn = isKeptOn

    /** Since when no device is connected, by a clock that also counts sleep; null while one is. */
    private var emptySince: Long? = null
    private var published: TetherStatus? = null

    @Volatile
    private var isCancelled = false

    /** True once everything is turned off. */
    @Volatile
    var isClosed = false
        private set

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

        if (mode == TetherMode.VPN) lookAtVpn() // a callback may be late
        await(FIRST_STATE_MS) { outgoing != null }
        val dns = synchronized(lock) { outgoing }?.let { connectivity.getLinkProperties(it)?.dnsServers }
        val servers = TetherPolicy.dnsServers(dns.orEmpty())
        // Requested before it exists: the request also keeps Android from dropping it as unused.
        connectivity.requestNetwork(testNetworkRequest(), ownNetworkCallback, events)
        isOwnRequested = true

        repeat(ROUTE_TRIES) { attempt ->
            makeOwnNetwork(servers)
            TetherEngine.start(checkNotNull(tun).descriptor.fd, MTU)
            synchronized(lock) { TetherEngine.use(outgoing?.networkHandle) }
            if (attempt == 0) setPhoneTimer()
            // Off first: a helper that was killed may have left it on.
            tethering.preferTestNetworks(false)
            tethering.preferTestNetworks(true)
            isHotspotRequested = true
            startHotspot()
            if (awaitOwnRoute()) return
            Log.w(TAG, "try ${attempt + 1}: ${describeRoute()}")
            takenInstead = synchronized(lock) { upstream }
            tethering.stop()
            check(await(HOTSPOT_STOP_MS) { !isHotspotOn }) { "the hotspot did not stop for another try" }
            TetherEngine.stop()
            dropOwnNetwork()
        }
        error(describeRoute())
    }

    @SuppressLint("WrongConstant") // a hidden transport, not in the SDK's list
    private fun testNetworkRequest() =
        NetworkRequest.Builder().clearCapabilities().addTransportType(TRANSPORT_TEST).build()

    /**
     * Makes the network that Android will route the hotspot into, one that Android will notice in time.
     *
     * When the hotspot starts, tethering asks for all networks, takes the phone's own connection, and
     * looks again when that connection is reported to it. If ours was reported before, it switches to
     * ours; if not, it stays with the phone's. Android reports networks in the same (random) order to
     * everyone, so the order can be read beforehand, and a network that would come too late is replaced.
     *
     * With Wi-Fi and mobile data both connected, tethering may take either, so at first ours must come
     * before every such network; if that proves unlikely, before the phone's default one.
     */
    private fun makeOwnNetwork(dns: List<InetAddress>) {
        val rival = phoneNetwork()
        val began = SystemClock.elapsedRealtime()
        var made = 0
        while (true) {
            val next = testNetworks.createTun(InetAddress.getByName(TUN_ADDRESS), TUN_PREFIX)
            tun = next
            testNetworks.publish(next, dns, life)
            check(awaitOwnNetwork(next.name)) { "the test network did not appear" }
            made++
            val own = synchronized(lock) { ownNetwork }
            val took = SystemClock.elapsedRealtime() - began
            val (order, internet) = reportOrder()
            val rivals = if (took < ORDER_STRICT_MS) internet + listOfNotNull(rival) else setOfNotNull(rival)
            val isInTime = TetherPolicy.isSeenInTime(order, own, rivals)
            if (isInTime || took > ORDER_BUDGET_MS) {
                Log.i(TAG, "network ${next.name}: number $made in $took ms, in time=$isInTime")
                return
            }
            dropOwnNetwork()
        }
    }

    /** Android may hold the callback back (see [look]), so between short waits this looks for itself. */
    private fun awaitOwnNetwork(name: String): Boolean {
        repeat((NETWORK_MS / NETWORK_LOOK_MS).toInt()) {
            if (await(NETWORK_LOOK_MS) { ownNetwork != null }) return true
            val found = networkOf(name) ?: return@repeat
            synchronized(lock) { if (ownNetwork == null) ownNetwork = found }
        }
        return synchronized(lock) { ownNetwork != null }
    }

    /** Deprecated in favour of callbacks, which are what does not arrive here. To go once they do. */
    @Suppress("DEPRECATION")
    private fun networkOf(name: String): Network? =
        connectivity.allNetworks.firstOrNull { connectivity.getLinkProperties(it)?.interfaceName == name }

    /** The connection tethering would take by itself, and did take if a try has already failed. */
    private fun phoneNetwork(): Network? {
        takenInstead?.let { return it }
        var best: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update { best = network }
        }
        connectivity.followPhoneNetwork(callback, events)
        await(ORDER_MS) { best != null }
        connectivity.unregisterNetworkCallback(callback)
        return synchronized(lock) { best }
    }

    /** The networks in the order Android reports them, and those that lead to the internet without a VPN. */
    private fun reportOrder(): Pair<List<Network>, Set<Network>> {
        val order = mutableListOf<Network>()
        val internet = mutableSetOf<Network>()
        var isComplete = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = update { order += network }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val isInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (isInternet) update { internet += network }
            }
        }
        connectivity.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), callback, events)
        // The reports come together; one more task behind them on the same thread marks their end.
        await(ORDER_MS) { ownNetwork in order }
        events.postDelayed({ synchronized(lock) { isComplete = true; lock.notifyAll() } }, ORDER_SETTLE_MS)
        await(ORDER_MS) { isComplete }
        connectivity.unregisterNetworkCallback(callback)
        return synchronized(lock) { order.toList() to internet.toSet() }
    }

    private fun dropOwnNetwork() {
        val network = synchronized(lock) { ownNetwork.also { ownNetwork = null } }
        step("tear down the test network") { network?.let(testNetworks::tearDown) }
        step("close the TUN") { tun?.descriptor?.close() }
        tun = null
    }

    /**
     * Whether the hotspot was routed to us. If not, the wait is short: until it is stopped, a device that
     * joins would go around TIM3Ray.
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
     * Direct mode follows the phone's own connection, whatever the VPN does.
     */
    private fun followOutgoing() {
        when (mode) {
            TetherMode.VPN -> connectivity.registerDefaultNetworkCallback(outgoingCallback, events)
            TetherMode.DIRECT -> connectivity.followPhoneNetwork(outgoingCallback, events)
        }
    }

    private val outgoingCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (mode == TetherMode.VPN) {
                lookAtVpn()
            } else if (!isToldByApp) {
                useOutgoing(network.takeIf { !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) })
            }
        }

        override fun onLost(network: Network) {
            if (mode == TetherMode.VPN) lookAtVpn() else if (!isToldByApp) useOutgoing(null)
        }
    }

    /**
     * From Android 16 on, the shell user is frozen like any idle app, and its network callbacks can come
     * minutes late. The app is not, so it says when to look: at the VPN of this moment, or at the phone's
     * own connection, which only the app can name. From any thread.
     */
    fun look(phoneNetwork: Long) {
        if (isCancelled || isClosed) return
        if (mode == TetherMode.VPN) {
            lookAtVpn()
        } else if (phoneNetwork >= 0) {
            isToldByApp = true
            useOutgoing(if (phoneNetwork == 0L) null else Network.fromNetworkHandle(phoneNetwork))
        }
    }

    /** Read and used in one go, or an older answer from another thread could win. */
    private fun lookAtVpn() = synchronized(lock) { useOutgoing(vpnNow()) }

    /** The network this process goes out over if it is a VPN: only then does one cover it. */
    private fun vpnNow(): Network? = connectivity.activeNetwork?.takeIf {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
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
            is TetherPolicy.Verdict.End -> finish(
                if (verdict.reason != TetherEnd.HOTSPOT_OFF) verdict.reason
                else TetherPolicy.whyHotspotOff(emptySince?.let { SystemClock.elapsedRealtime() - it }, isKeptOn, idleLimitMs)
            )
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
        emptySince = if (count > 0) null else emptySince ?: SystemClock.elapsedRealtime()
        if (count > 0 || isKeptOn) {
            worker.removeCallbacks(idleCheck)
            isIdleTimerSet = false
        } else if (!isIdleTimerSet) {
            isIdleTimerSet = true
            carriedAtIdleStart = carried()
            worker.postDelayed(idleCheck, idleLimitMs)
        }
    }

    /** From any thread: the user changed the choice. It counts at once, from now for the ten minutes. */
    fun keepOn(isWanted: Boolean) {
        worker.post {
            if (isFinished || isKeptOn == isWanted) return@post
            isKeptOn = isWanted
            emptySince = null
            if (!isStarted) return@post
            setPhoneTimer()
            watchIdle(synchronized(lock) { clients })
        }
    }

    private fun setPhoneTimer() = step("set the phone's own timer") {
        Log.i(TAG, "keep on without devices=$isKeptOn, the phone's timer follows=${phoneTimer.set(!isKeptOn)}")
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
        step("give the phone its own timer back") { phoneTimer.restore() }
        step("stop following networks") { connectivity.unregisterNetworkCallback(outgoingCallback) }
        step("stop the engine") { TetherEngine.stop() }
        step("release the test network") { if (isOwnRequested) connectivity.unregisterNetworkCallback(ownNetworkCallback) }
        dropOwnNetwork()

        Log.i(TAG, "ended: $end $detail hotspotOff=$isOff")
        isClosed = true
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
        /** Readable and writable by the shell user only. */
        private val TIMER_MARKER = File("/data/local/tmp/.tim3_hotspot_timer")

        fun phoneTimer(tethering: Tethering) = PhoneTimer(TIMER_MARKER, tethering::isPhoneTimerOn, tethering::setPhoneTimer)

        private const val TAG = HELPER_LOG_TAG

        /** From the block reserved for documentation (RFC 5737): it cannot clash with a real network. */
        private const val TUN_ADDRESS = "192.0.2.2"
        private const val TUN_PREFIX = 24
        private const val MTU = 1500

        /** NetworkCapabilities.TRANSPORT_TEST, hidden. */
        private const val TRANSPORT_TEST = 7

        private const val FIRST_STATE_MS = 2_000L
        private const val NETWORK_MS = 10_000L
        private const val NETWORK_LOOK_MS = 500L
        private const val HOTSPOT_START_MS = 15_000L
        private const val HOTSPOT_STOP_MS = 8_000L
        private const val ROUTE_SETTLE_MS = 1_000L
        private const val ROUTE_TRIES = 4
        private const val ORDER_STRICT_MS = 1_500L
        private const val ORDER_BUDGET_MS = 3_000L
        private const val ORDER_MS = 1_000L
        private const val ORDER_SETTLE_MS = 30L
        private const val UPSTREAM_GRACE_MS = 10_000L
        private const val STOP_TRIES = 2
    }
}
