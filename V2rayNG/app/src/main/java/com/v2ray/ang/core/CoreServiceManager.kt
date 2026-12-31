package com.v2ray.ang.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.system.OsConstants
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.contracts.IDialerService
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.HotspotAddressWatcher
import com.v2ray.ang.handler.HotspotShareServer
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.DialerNativeService
import com.v2ray.ang.service.DialerWebviewService
import com.v2ray.ang.service.NetworkMonitor
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.ProcessFinder
import java.lang.ref.SoftReference
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

object CoreServiceManager {

    private val coreController: CoreController = CoreNativeManager.newCoreController(CoreCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    private var currentConfig: ProfileItem? = null
    private var processFinder: XrayProcessFinder? = null
    private var browserDialer: IDialerService? = null
    private var networkMonitor: NetworkMonitor? = null
    private val connectionTestScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Set while a reload stops and relaunches the core; a second reload is refused meanwhile. */
    private val reloading = AtomicBoolean(false)

    /**
     * TIM3Ray: true from a successful [startCoreLoop] until [stopCoreLoop], i.e. while the user wants
     * the tunnel up. The watchdog only probes or reloads inside that window, and a reload that races
     * a stop undoes its own launch.
     */
    @Volatile
    private var serviceActive = false

    /** TIM3Ray auto-reconnect: owns the probe job; children are cancelled by [stopCoreLoop]. */
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchdogLock = Any()
    private var watchdogJob: Job? = null

    @Volatile
    private var watchdogFailures = 0

    /** TIM3Ray auto-switch: one round of trying configs at a time, in [watchdogScope]. */
    private var switchJob: Job? = null

    /** TIM3Ray auto-switch: decided once per session at start, see [AutoSwitchPolicy.isActive]. */
    @Volatile
    private var autoSwitchActive = false

    /** TIM3Ray: START_SUCCESS was sent in this session (auto-switch sends it when a later config works). */
    @Volatile
    private var startReported = false

    /** TIM3Ray: the last test's outcome in this session, null before the first; the Home screen shows it. */
    @Volatile
    private var tunnelWorks: Boolean? = null

    /** TIM3Ray auto-switch: fingerprint -> time until which a failed config is tried last. Switch job only. */
    private val switchCooldown = HashMap<String, Long>()

    /** TIM3Ray auto-switch: the "all configs failed" notice is shown once per session. */
    @Volatile
    private var allFailedNoticeShown = false

    /** TIM3Ray auto-switch: the session's main config (selected at connect); a backup runs while the selection differs. */
    @Volatile
    private var primaryGuid: String? = null

    /** TIM3Ray auto-switch: the config auto-switch itself selected last, so a stop can put the main one back. */
    @Volatile
    private var autoSelectedGuid: String? = null

    /** TIM3Ray auto-switch: tests of the main config while a backup runs; null while the main one runs. */
    @Volatile
    private var recovery: AutoSwitchPolicy.Recovery? = null

    /** TIM3Ray auto-switch: when this session last went back to the main config, for the flapping hold. */
    @Volatile
    private var switchedBackAt: Long? = null

    /** TIM3Ray auto-switch: no main-config tests before this time (it flapped). */
    @Volatile
    private var flapHoldUntil = 0L

    /** TIM3Ray auto-switch: set while a restart stops the service, so the next start carries on. */
    @Volatile
    private var restarting = false

    /** TIM3Ray auto-switch: the main config and the config in use, carried over a restart. */
    @Volatile
    private var carried: AutoSwitchPolicy.Carried? = null

    @Volatile
    private var screenOn = true

    /** Tun descriptor the core was started with, null in the proxy only and root run modes. */
    private var currentVpnInterface: ParcelFileDescriptor? = null

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            val service = value?.get()?.getService()
            CoreNativeManager.initCoreEnv(service)
            if (service != null && processFinder == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                processFinder = XrayProcessFinder(service)
                coreController.registerProcessFinder(processFinder)
            }
        }

    /**
     * Checks if the V2Ray service is running.
     * @return True if the service is running, false otherwise.
     */
    fun isRunning() = coreController.isRunning

    /**
     * Gets the name of the currently running server.
     * @return The name of the running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean {
        if (isRunning()) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Core already running")
            return false
        }

        val service = getService()
        if (service == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Service is null")
            return false
        }

        try {
            doStartCoreLoop(service, vpnInterface)
            return true
        } catch (e: Exception) {
            val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: $message", e)
            // TIM3Ray SSH: a start that failed after the tunnel was prepared must not leave it running.
            SshTunnelManager.stop()
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
            NotificationManager.cancelNotification()
            return false
        }
    }

    @Throws(Exception::class)
    private fun doStartCoreLoop(service: Service, vpnInterface: ParcelFileDescriptor?) {
        // First connect from a one-tap link can beat the main screen's asset copy; the core then can't
        // open geosite.dat. initAssets only copies what is missing, so it is cheap on later starts.
        try {
            SettingsManager.initAssets(service, service.assets)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: initAssets failed", e)
        }
        val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
        mFilter.addAction(Intent.ACTION_SCREEN_ON)
        mFilter.addAction(Intent.ACTION_SCREEN_OFF)
        mFilter.addAction(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(service, mMsgReceive, mFilter, Utils.receiverFlags())
        // Covers every way to start: main screen, link, tile, widget, boot, restart.
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_TIM3_STARTING, "")

        currentVpnInterface = vpnInterface
        startReported = false
        tunnelWorks = null
        allFailedNoticeShown = false
        val selectedNow = MmkvManager.getSelectServer()
        restarting = false
        val carry = carried
        carried = null
        primaryGuid = AutoSwitchPolicy.sessionPrimary(
            carry, selectedNow, carry?.let { MmkvManager.decodeServerConfig(it.primaryGuid) } != null
        )
        // After a restart on a backup, the backup in use stays auto-selected, so a later stop selects the main config again.
        autoSelectedGuid = if (primaryGuid != selectedNow) selectedNow else null
        recovery = null
        switchedBackAt = null
        flapHoldUntil = 0L
        autoSwitchActive = decideAutoSwitch()
        launchCore(service, vpnInterface)
        // Before the monitor registers, so an early handover is not refused by reloadCore().
        serviceActive = true
        startNetworkMonitor(service)
        startWatchdog(service)
        if (autoSwitchActive) beginAutoSwitch(service, initial = true)
    }

    @Throws(Exception::class)
    private fun launchCore(service: Service, vpnInterface: ParcelFileDescriptor?, isReload: Boolean = false) {
        val guid = MmkvManager.getSelectServer() ?: error("No server selected")
        val config = MmkvManager.decodeServerConfig(guid) ?: error("Failed to decode server config")

        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Starting core loop for ${config.remarks}")
        // TIM3Ray SSH: the tunnel starts first, since the Xray config points at its loopback port.
        // Its login continues in the background; see sshEvents() for when the UI hears of it.
        val isSsh = SshTunnelManager.prepare(service, config, sshEvents(service, isReload))
        val result = CoreConfigManager.getV2rayConfig(service, guid)
        LogUtil.d(AppConfig.TAG, result.content)
        if (!result.status) {
            error(result.errorMessage.ifBlank { "Failed to get V2Ray config" })
        }

        currentConfig = config
        var tunFd = vpnInterface?.fd ?: 0
        val dialerMode = BrowserDialerMode.from(config.browserDialerMode)
        val dialerAddr = if (dialerMode != null) {
            "127.0.0.1:${Utils.findRandomFreePort()}"
        } else {
            ""
        }
        if (SettingsManager.isUsingHevTun()) {
            tunFd = 0
        }

        if (!isReload) NotificationManager.beginSession()
        NotificationManager.showNotification(currentConfig)
        if (dialerAddr.isNotNullEmpty()) {
            CoreNativeManager.reconcileBrowserDialer(dialerAddr)
        }
        coreController.startLoop(result.content, tunFd)

        if (!isRunning()) {
            error("Core failed to start")
        }

        if (browserDialer != null) {
            browserDialer!!.stop()
            browserDialer = null
        }
        when (dialerMode) {
            BrowserDialerMode.OKHTTP -> {
                browserDialer = DialerNativeService()
                browserDialer!!.start(service, dialerAddr)
            }

            BrowserDialerMode.WEBVIEW -> {
                browserDialer = DialerWebviewService()
                browserDialer!!.start(service, dialerAddr)
            }

            else -> {}
        }

        if (SshStartReport.successWhenCoreStarts(isReload, isSsh)) {
            startReported = true
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
        }
        NotificationManager.startSpeedNotification()
        startHotspotShare()
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core started successfully")
    }

    /**
     * TIM3Ray SSH: "connected" is sent once the SSH login succeeds, not when Xray starts. A failed
     * first login is shown like any start failure, then the service stops through its normal stop
     * path (all run modes). During a reload nothing is reported: the tunnel reconnects on demand
     * and the watchdog keeps probing.
     */
    private fun sshEvents(service: Service, isReload: Boolean) = object : SshTunnelManager.Events {
        override fun onReady() {
            if (SshStartReport.successWhenLoggedIn(isReload)) {
                startReported = true
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
            }
        }

        override fun onFailed(message: String) {
            if (isReload) return
            val mode = SshStartReport.runMode(currentVpnInterface != null, SettingsManager.isRootMode())
            if (autoSwitchActive) {
                // The auto-switch round awaits this login and moves on to the next config.
                LogUtil.w(
                    AppConfig.TAG,
                    "StartCore-Manager: SSH login failed, auto-switch continues (mode=$mode, phase=start, guid=${MmkvManager.getSelectServer()}): $message"
                )
                return
            }
            LogUtil.e(
                AppConfig.TAG,
                "StartCore-Manager: SSH login failed (mode=$mode, phase=start, guid=${MmkvManager.getSelectServer()}): $message"
            )
            mainHandler.post {
                if (!SshStartReport.failWhenLoginFails(isReload, serviceActive)) return@post
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
                serviceControl?.get()?.stopService()
            }
        }

        override fun onNotice(message: String) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: SSH notice (phase=${if (isReload) "reload" else "start"}, guid=${MmkvManager.getSelectServer()}): $message"
            )
            showNotice(service, message)
        }
    }

    /** A long toast from the core process, posted to the main thread. */
    private fun showNotice(service: Service, message: String) {
        mainHandler.post {
            if (serviceActive) Toast.makeText(service, message, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Stops the V2Ray core service.
     * Unregisters broadcast receivers, stops notifications, and shuts down plugins.
     * @return True if the core was stopped successfully, false otherwise.
     */
    /** TIM3Ray: serve the hotspot setup page and PAC file while the proxy is shared. */
    private fun startHotspotShare() {
        val service = getService()
        if (!SettingsManager.isProxySharing()) {
            HotspotShareServer.stop()
            service?.let { HotspotAddressWatcher.stop(it) }
            return
        }
        val started = HotspotShareServer.start(SettingsManager.getHotspotInfoPort(), SettingsManager.getSocksPort())
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: hotspot share page started=$started")
        // TIM3Ray: tell the user when the hotspot address changes (e.g. after a reboot) while sharing.
        service?.let { HotspotAddressWatcher.start(it) }
    }

    fun stopCoreLoop(): Boolean {
        // First, so a probe or reload already in flight sees the session is over and undoes itself.
        serviceActive = false
        cancelWatchdog()
        cancelAutoSwitch()
        HotspotShareServer.stop()
        SshTunnelManager.stop()
        connectionTestScope.coroutineContext.cancelChildren()
        val service = getService() ?: return false
        val stopKind = if (restarting) AppConfig.TIM3_STATE_RESTARTING else ""
        HotspotAddressWatcher.stop(service)

        networkMonitor?.unregister()
        networkMonitor = null
        currentVpnInterface = null

        if (isRunning()) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    coreController.stopLoop()
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to stop V2Ray loop", e)
                }
            }
        }

        // Close existing browser dialer
        CoreNativeManager.reconcileBrowserDialer("")
        if (browserDialer != null) {
            browserDialer!!.stop()
            browserDialer = null
        }

        restoreMainConfigSelection(service)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, stopKind)
        NotificationManager.cancelNotification()

        try {
            service.unregisterReceiver(mMsgReceive)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to unregister receiver", e)
        }

        return true
    }

    /**
     * Subscribes to upstream network changes for whichever run mode is active.
     * All three services share this manager, so the tunnel recovers from a handover in proxy only
     * and root mode as well, not just behind the VPN interface.
     */
    private fun startNetworkMonitor(service: Service) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (networkMonitor != null) return

        val connectivity = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        lateinit var monitor: NetworkMonitor
        monitor = NetworkMonitor(
            connectivity = connectivity,
            onUnderlyingNetworksChanged = { networks -> serviceControl?.get()?.setUnderlyingNetworks(networks) },
            onHandover = {
                // Only the monitor this manager still owns may act; a late callback from a stopped
                // session must not reload anything.
                if (networkMonitor === monitor && isRunning()) {
                    if (autoSwitchActive) preselectForNetwork(service)
                    reloadCore()
                    scheduleProbe(ReconnectPolicy.VERIFY_DELAY_MS)
                }
            },
            onRegained = {
                if (networkMonitor === monitor) scheduleProbe(ReconnectPolicy.VERIFY_DELAY_MS)
            },
        )
        networkMonitor = monitor.also { it.register() }
    }

    /**
     * Restarts the core in place after the upstream network changed: the service, the notification
     * and the VPN interface all stay up, so nothing of this is visible.
     *
     * The config is rebuilt on purpose, outbound server domains are resolved while building it and
     * an address resolved on a network that is gone can be unusable on the new one.
     *
     * @param allowStopped TIM3Ray watchdog: also relaunch a core that stopped while the service is
     *   still up (an earlier reload failed), which otherwise black-holes all traffic.
     * @return True if the core is running again.
     */
    private fun reloadCore(allowStopped: Boolean = false): Boolean {
        val service = getService() ?: return false
        if (!serviceActive) return false
        val wasRunning = isRunning()
        if (!wasRunning && !allowStopped) return false
        if (!reloading.compareAndSet(false, true)) return false

        return try {
            val tunFd = currentVpnInterface

            connectionTestScope.coroutineContext.cancelChildren()
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload start, wasRunning=$wasRunning")

            if (wasRunning) {
                NotificationManager.keepTrafficBeforeReload()
                coreController.stopLoop()
            }
            launchCore(service, tunFd, isReload = true)

            if (!serviceActive) {
                // stopCoreLoop() ran while this reload was relaunching; it saw no running core,
                // so stop the one started here instead of letting it outlive the session.
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Stop raced a core reload, stopping the relaunched core")
                undoRacedLaunch()
                return false
            }
            if (!wasRunning) {
                // The UI showed the earlier failure; tell it the tunnel is back without a toast.
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningState())
            }

            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload finished")
            true
        } catch (e: Exception) {
            val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
            LogUtil.e(
                AppConfig.TAG,
                "StartCore-Manager: Failed to reload core (phase=reload, guid=${MmkvManager.getSelectServer()}): $message",
                e
            )
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
            false
        } finally {
            reloading.set(false)
        }
    }

    /** Releases what [launchCore] acquired when a stop raced the reload that called it. */
    private fun undoRacedLaunch() {
        HotspotShareServer.stop()
        getService()?.let { HotspotAddressWatcher.stop(it) }
        SshTunnelManager.stop()
        try {
            coreController.stopLoop()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to stop core after a raced reload (phase=stop)", e)
        }
        CoreNativeManager.reconcileBrowserDialer("")
        browserDialer?.stop()
        browserDialer = null
        NotificationManager.cancelNotification()
    }

    /** TIM3Ray auto-reconnect: arms the watchdog for a freshly started session. */
    private fun startWatchdog(service: Service) {
        watchdogFailures = 0
        screenOn = (service.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        ReconnectPolicy.nextProbeDelayMs(0, screenOn)?.let { scheduleProbe(it) }
    }

    /** Replaces any pending probe with one after [delayMs]. No-op outside a session or when disabled. */
    private fun scheduleProbe(delayMs: Long) {
        synchronized(watchdogLock) {
            if (!serviceActive || !SettingsManager.isAutoReconnectEnabled()) return
            val previous = watchdogJob
            watchdogJob = watchdogScope.launch {
                delay(delayMs)
                runProbe()
            }
            previous?.cancel()
        }
    }

    private fun cancelWatchdog() {
        synchronized(watchdogLock) {
            watchdogJob?.cancel()
            watchdogJob = null
        }
    }

    /**
     * One watchdog round: probe the tunnel, reload the core if [ReconnectPolicy] says so, and
     * schedule the next round. Must stay the last thing the probe job does (see [scheduleProbe]).
     */
    private suspend fun runProbe() {
        if (!serviceActive) return
        if (reloading.get() || isSwitching()) {
            scheduleProbe(ReconnectPolicy.VERIFY_DELAY_MS)
            return
        }
        val coreRunning = isRunning()
        val probeOk = coreRunning && probeTunnel()
        // measureDelay is native and ignores cancellation; drop a result a newer trigger replaced.
        currentCoroutineContext().ensureActive()

        val outcome = ReconnectPolicy.onProbeResult(
            coreRunning = coreRunning,
            probeSucceeded = probeOk,
            networkAvailable = networkMonitor?.hasUpstream ?: true,
            failuresBefore = watchdogFailures,
        )
        watchdogFailures = outcome.failures
        when {
            probeOk -> noteTunnel(true)
            // One miss can be a slow server; without a network there is no doubt.
            outcome.failures >= ReconnectPolicy.FAILURES_BEFORE_RELOAD || networkMonitor?.hasUpstream == false -> noteTunnel(false)
        }
        if (outcome.reload && autoSwitchActive && AutoSwitchPolicy.shouldSwitch(outcome.failures)) {
            // The same config already failed after a reload: try the next ones.
            getService()?.let { beginAutoSwitch(it, initial = false) }
        } else if (outcome.reload) {
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: Watchdog: no traffic through the tunnel (failures=${outcome.failures}, " +
                        "coreRunning=$coreRunning, guid=${MmkvManager.getSelectServer()}), reloading core"
            )
            reloadCore(allowStopped = true)
            currentCoroutineContext().ensureActive()
        } else if (probeOk && autoSwitchActive) {
            // A backup carries traffic: see whether the main config works again.
            getService()?.let { runRecoveryStep(it) }
            currentCoroutineContext().ensureActive()
        }
        ReconnectPolicy.nextProbeDelayMs(watchdogFailures, screenOn)?.let { scheduleProbe(it) }
    }

    /** What a screen that opens now has to know about the running tunnel. */
    private fun runningState(): String = when {
        // Up but not reported yet (SSH login or auto-switch still going): say so.
        !startReported -> AppConfig.TIM3_STATE_STARTING
        else -> when (tunnelWorks) {
            null -> AppConfig.TIM3_STATE_UNCHECKED
            true -> ""
            false -> AppConfig.TIM3_STATE_NO_TRAFFIC
        }
    }

    /** Tells the Home screen, only when it changes. */
    private fun noteTunnel(works: Boolean) {
        if (tunnelWorks == works || !serviceActive) return
        tunnelWorks = works
        if (!startReported) return
        getService()?.let { MessageHelper.sendMsg2UI(it, AppConfig.MSG_TIM3_TUNNEL, if (works) "" else AppConfig.TIM3_STATE_NO_TRAFFIC) }
    }

    // ── TIM3Ray auto-switch ────────────────────────────────────────────────────

    /** Whether this session switches configs: read from settings and the session's main config only. */
    private fun decideAutoSwitch(): Boolean {
        if (!SettingsManager.isAutoSwitchEnabled()) return false
        val selected = (primaryGuid ?: MmkvManager.getSelectServer())?.let { MmkvManager.decodeServerConfig(it) } ?: return false
        return AutoSwitchPolicy.isActive(
            enabled = true,
            selectedType = selected.configType,
            selectedFingerprint = AutoSwitchPolicy.fingerprint(selected),
            order = SettingsManager.getAutoSwitchOrder(),
        )
    }

    private fun isSwitching(): Boolean = synchronized(watchdogLock) { switchJob?.isActive == true }

    /** Starts one round of trying configs unless one is running. [initial]: the connect the user just made. */
    private fun beginAutoSwitch(service: Service, initial: Boolean) {
        synchronized(watchdogLock) {
            if (!serviceActive || switchJob?.isActive == true) return
            switchJob = watchdogScope.launch { runSwitchRound(service, initial) }
        }
    }

    private fun cancelAutoSwitch() {
        synchronized(watchdogLock) {
            switchJob?.cancel()
            switchJob = null
        }
        autoSwitchActive = false
    }

    /**
     * Checks the running config and, while it carries no traffic, moves through the user's list:
     * select the next config, reload the core (the watchdog's path, so every run mode and the
     * hotspot proxy carry on), check again. Ends at the first config that works or once every
     * config was tried. [roundStartGuid]: the config before the round, for the "now using" notice.
     */
    private suspend fun runSwitchRound(service: Service, initial: Boolean, roundStartGuid: String? = MmkvManager.getSelectServer()) {
        val tried = HashSet<String>()
        if (initial) {
            switchCooldown.clear()
            if (preselectForNetwork(service) != null) reloadCore(allowStopped = true)
        }
        while (serviceActive) {
            val guid = MmkvManager.getSelectServer() ?: return
            val selected = MmkvManager.decodeServerConfig(guid)
            val fingerprint = selected?.let { AutoSwitchPolicy.fingerprint(it) }
            val works = verifyRunningConfig(selected)
            currentCoroutineContext().ensureActive()
            if (!serviceActive) return
            if (works) {
                onSwitchConfigWorks(service, fingerprint, switchedTo = selected?.remarks?.takeIf { guid != roundStartGuid })
                return
            }
            val now = System.currentTimeMillis()
            fingerprint?.let {
                tried += it
                switchCooldown[it] = now + AutoSwitchPolicy.COOLDOWN_MS
            }
            if (networkMonitor?.hasUpstream == false) {
                // No network: a failure says nothing about the configs. The watchdog resumes later.
                LogUtil.i(AppConfig.TAG, "StartCore-Manager: Auto-switch paused, no upstream network (guid=$guid)")
                return
            }
            val next = AutoSwitchPolicy.next(resolvedSwitchOrder(), fingerprint, tried, switchCooldown, now) ?: break
            LogUtil.w(
                AppConfig.TAG,
                "StartCore-Manager: Auto-switch: config carried no traffic, trying the next one (from=$guid, to=${next.guid})"
            )
            selectForSwitch(service, next.guid)
            reloadCore(allowStopped = true)
            currentCoroutineContext().ensureActive()
        }
        if (serviceActive) onSwitchRoundFailed(service, initial)
    }

    /** The running config carries a request in time; an SSH config first has to log in. */
    private suspend fun verifyRunningConfig(selected: ProfileItem?): Boolean {
        if (selected?.configType == EConfigType.SSH) {
            if (SshTunnelManager.awaitLogin(AutoSwitchPolicy.SSH_LOGIN_CAP_MS) != true) return false
        }
        return probeWithin(AutoSwitchPolicy.timeoutMs(SettingsManager.getAutoSwitchTimeoutS()))
    }

    /**
     * One test request through the core within [budgetMs]. The native test has its own fixed
     * 12 s timeout and ignores cancellation, so a late result is simply dropped here.
     */
    private suspend fun probeWithin(budgetMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + budgetMs
        for (second in booleanArrayOf(false, true)) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return false
            val url = SettingsManager.getDelayTestUrl(second)
            val attempt = watchdogScope.async {
                try {
                    coreController.measureDelay(url)
                } catch (e: Exception) {
                    -1L
                }
            }
            val delayMs = withTimeoutOrNull(left) { attempt.await() } ?: return false
            if (delayMs >= 0) return true
        }
        return false
    }

    /** [switchedTo]: name of the config the round moved to, null when the starting config works. */
    private fun onSwitchConfigWorks(service: Service, fingerprint: String?, switchedTo: String?) {
        fingerprint?.let {
            switchCooldown.remove(it)
            SettingsManager.setAutoSwitchLastSuccess(currentNetworkKey(service), it)
        }
        trackRecovery()
        watchdogFailures = 0
        noteTunnel(true)
        if (!startReported) {
            startReported = true
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
        }
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Auto-switch: running config works (guid=${MmkvManager.getSelectServer()})")
        if (switchedTo != null) showNotice(service, service.getString(R.string.tim3_auto_switch_now_using, switchedTo))
        ReconnectPolicy.nextProbeDelayMs(0, screenOn)?.let { scheduleProbe(it) }
    }

    /**
     * Every config failed once. At the connect the user just made, stop with the start-error
     * dialog so they know at once. Later in a session, keep it up: the watchdog retries with its
     * back-off, and stops retrying with the screen off after its limit.
     */
    private fun onSwitchRoundFailed(service: Service, initial: Boolean) {
        val mode = SshStartReport.runMode(currentVpnInterface != null, SettingsManager.isRootMode())
        LogUtil.e(
            AppConfig.TAG,
            "StartCore-Manager: Auto-switch: no config carried traffic (mode=$mode, phase=${if (initial) "start" else "watchdog"}, guid=${MmkvManager.getSelectServer()})"
        )
        if (initial) {
            val message = service.getString(R.string.tim3_auto_switch_all_failed)
            mainHandler.post {
                if (!serviceActive) return@post
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
                serviceControl?.get()?.stopService()
            }
            return
        }
        if (!allFailedNoticeShown) {
            allFailedNoticeShown = true
            showNotice(service, service.getString(R.string.tim3_auto_switch_all_failed_retry))
        }
        noteTunnel(false)
        watchdogFailures = maxOf(watchdogFailures, AutoSwitchPolicy.SWITCH_AFTER_FAILURES)
        ReconnectPolicy.nextProbeDelayMs(watchdogFailures, screenOn)?.let { scheduleProbe(it) }
    }

    /**
     * The session's main config and its backups in order, resolved to the configs saved now (GUIDs
     * change when a subscription updates); see [AutoSwitchPolicy.chain].
     */
    private fun resolvedSwitchOrder(): List<AutoSwitchPolicy.Entry> {
        val primary = primaryGuid?.let { guid ->
            MmkvManager.decodeServerConfig(guid)?.let { AutoSwitchPolicy.fingerprint(it) }?.let { AutoSwitchPolicy.Entry(guid, it) }
        }
        val profiles = MmkvManager.decodeAllServerList().mapNotNull { guid ->
            MmkvManager.decodeServerConfig(guid)?.let { guid to it }
        }
        return AutoSwitchPolicy.chain(primary, AutoSwitchPolicy.resolve(SettingsManager.getAutoSwitchOrder(), profiles).entries)
    }

    /** Selects [guid] for the next core start and tells the UI; the stop path undoes it (see [restoreMainConfigSelection]). */
    private fun selectForSwitch(service: Service, guid: String) {
        if (!serviceActive) return
        autoSelectedGuid = guid
        MmkvManager.setSelectServer(guid)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_TIM3_SERVER_SWITCHED, guid)
    }

    /**
     * After a config was confirmed: while a backup runs, keep (or start) testing the main
     * config; when a backup took over soon after going back, hold it for a while first.
     */
    private fun trackRecovery() {
        val selected = MmkvManager.getSelectServer()
        if (selected == null || selected == primaryGuid) {
            recovery = null
            return
        }
        if (recovery != null) return
        val now = System.currentTimeMillis()
        val hold = AutoSwitchPolicy.flapHoldUntil(switchedBackAt?.let { now - it }, now)
        if (hold > 0) {
            flapHoldUntil = hold
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Auto-switch: main config failed soon after going back, keeping the backup for 30 min (guid=$primaryGuid)")
        }
        switchedBackAt = null
        recovery = AutoSwitchPolicy.startRecovery(now, flapHoldUntil)
    }

    /**
     * One step of going back to the main config, run after a healthy probe of a backup:
     * test the main config outside the tunnel when due, and once it passed enough times,
     * switch back while the tunnel is quiet (or after the wait limit).
     */
    private suspend fun runRecoveryStep(service: Service) {
        val primary = primaryGuid ?: return
        if (MmkvManager.getSelectServer() == primary) {
            recovery = null
            return
        }
        var state = recovery ?: return
        if (AutoSwitchPolicy.recoveryCheckDue(state, System.currentTimeMillis())) {
            val passed = try {
                SpeedtestManager.realPing(service, primary) >= 0
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Auto-switch: main config test failed (phase=recovery, guid=$primary)", e)
                false
            }
            currentCoroutineContext().ensureActive()
            if (!serviceActive || recovery !== state) return
            state = AutoSwitchPolicy.afterRecoveryCheck(state, passed, System.currentTimeMillis())
            recovery = state
            LogUtil.i(
                AppConfig.TAG,
                "StartCore-Manager: Auto-switch: main config test passed=$passed (passes=${state.passes}, fails=${state.fails}, guid=$primary)"
            )
        }
        if (state.readySince == null) return
        val quiet = isTunnelQuiet()
        currentCoroutineContext().ensureActive()
        if (!serviceActive || recovery !== state) return
        if (AutoSwitchPolicy.shouldSwitchBack(state, quiet, System.currentTimeMillis())) beginSwitchBack(service, primary)
    }

    /**
     * The app's traffic over a short sample. The tunnel's server connections belong to this app,
     * so a low count means nothing (a call, a download) would be cut by switching now.
     */
    private suspend fun isTunnelQuiet(): Boolean {
        val uid = android.os.Process.myUid()
        fun total(): Long {
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            return if (rx < 0 || tx < 0) -1L else rx + tx
        }
        val before = total()
        delay(AutoSwitchPolicy.QUIET_SAMPLE_MS)
        return AutoSwitchPolicy.isQuiet(before, total())
    }

    /** Selects the main config again and confirms it like any switch; the backups take over if it fails. */
    private fun beginSwitchBack(service: Service, primary: String) {
        synchronized(watchdogLock) {
            if (!serviceActive || switchJob?.isActive == true) return
            switchJob = watchdogScope.launch {
                val from = MmkvManager.getSelectServer()
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Auto-switch: main config works again, going back (from=$from, to=$primary)")
                recovery = null
                switchedBackAt = System.currentTimeMillis()
                selectForSwitch(service, primary)
                reloadCore(allowStopped = true)
                currentCoroutineContext().ensureActive()
                runSwitchRound(service, initial = false, roundStartGuid = from)
            }
        }
    }

    /**
     * At stop: when auto-switch left a backup selected, select the main config again so the
     * next connect starts from the user's choice. A config the user picked meanwhile is kept.
     * A restart instead carries the session over (see [AutoSwitchPolicy.carryOverRestart]).
     */
    private fun restoreMainConfigSelection(service: Service) {
        val primary = primaryGuid
        val auto = autoSelectedGuid
        primaryGuid = null
        autoSelectedGuid = null
        recovery = null
        val selected = MmkvManager.getSelectServer()
        if (restarting) {
            restarting = false
            carried = AutoSwitchPolicy.carryOverRestart(primary, auto, selected)
            return
        }
        // A second stop of the same session finds nothing left; it must not drop what a restart carries.
        if (primary == null) return
        carried = null
        if (auto == null) return
        if (selected != auto || selected == primary) return
        if (MmkvManager.decodeServerConfig(primary) == null) return
        MmkvManager.setSelectServer(primary)
        MessageHelper.sendMsg2UI(service, AppConfig.MSG_TIM3_SERVER_SWITCHED, primary)
    }

    /**
     * Selects the config that last worked on the current network, when the running config is in
     * the list and another one worked there before. Returns its GUID when the selection changed.
     */
    private fun preselectForNetwork(service: Service): String? {
        val guid = MmkvManager.getSelectServer() ?: return null
        val selectedFp = MmkvManager.decodeServerConfig(guid)?.let { AutoSwitchPolicy.fingerprint(it) }
        val last = SettingsManager.getAutoSwitchLastSuccess(currentNetworkKey(service))
        val target = AutoSwitchPolicy.startGuid(selectedFp, resolvedSwitchOrder(), last) ?: return null
        if (target == guid) return null
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Auto-switch: using the config that last worked on this network (guid=$target)")
        selectForSwitch(service, target)
        return target
    }

    /** Network kind plus, for mobile data, the data SIM's operator; see [AutoSwitchPolicy.networkKey]. */
    private fun currentNetworkKey(service: Service): String {
        val connectivity = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = networkMonitor?.upstreamNetwork?.let { connectivity?.getNetworkCapabilities(it) }
        val transport = when {
            caps == null -> "unknown"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
        val operator = if (transport == "cell") {
            try {
                val telephony = service.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val dataSub = SubscriptionManager.getDefaultDataSubscriptionId()
                val forData = if (dataSub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    telephony?.createForSubscriptionId(dataSub)
                } else {
                    telephony
                }
                forData?.networkOperatorName
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Auto-switch: operator name unavailable", e)
                null
            }
        } else {
            null
        }
        return AutoSwitchPolicy.networkKey(transport, operator)
    }


    /** A request through the tunnel, with the same primary and fallback test URLs as the UI test. */
    private fun probeTunnel(): Boolean {
        for (second in booleanArrayOf(false, true)) {
            try {
                if (coreController.measureDelay(SettingsManager.getDelayTestUrl(second)) >= 0) return true
            } catch (e: Exception) {
                LogUtil.w(
                    AppConfig.TAG,
                    "StartCore-Manager: Watchdog probe failed (phase=probe, fallbackUrl=$second, guid=${MmkvManager.getSelectServer()})",
                    e
                )
            }
        }
        return false
    }

    /** Screen events: probe soon after the screen turns on; stop healthy probing while it is off. */
    private fun onScreenStateChanged(on: Boolean) {
        screenOn = on
        if (on) {
            scheduleProbe(ReconnectPolicy.VERIFY_DELAY_MS)
        } else if (watchdogFailures == 0) {
            cancelWatchdog()
        }
    }

    /** TIM3Ray: re-reads the auto-reconnect and notification options after the UI changed them. */
    private fun applyTim3Settings() {
        if (!serviceActive) return
        // Auto-switch on/off or its list changed: takes effect for this session too.
        autoSwitchActive = decideAutoSwitch()
        NotificationManager.showNotification(currentConfig)
        NotificationManager.startSpeedNotification()
        if (SettingsManager.isAutoReconnectEnabled()) {
            ReconnectPolicy.nextProbeDelayMs(watchdogFailures, screenOn)?.let { scheduleProbe(it) }
        } else {
            cancelWatchdog()
        }
    }

    /**
     * Queries and resets all outbound traffic counters in one core call.
     * Go side format: tag,direction,value;tag,direction,value;
     */
    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> {
        // The stats manager is gone once the core stops, querying it then reaches into freed state.
        if (!isRunning()) return emptyList()

        val payload = coreController.queryAllOutboundTrafficStats()

        val result = ArrayList<OutboundTrafficStat>()

        payload.split(';').forEach { entry ->
            if (entry.isBlank()) return@forEach

            val parts = entry.split(',', limit = 3)
            if (parts.size != 3) return@forEach

            val value = parts[2].toLongOrNull() ?: return@forEach

            result.add(
                OutboundTrafficStat(
                    tag = parts[0],
                    direction = parts[1],
                    value = value,
                )
            )
        }
//        LogUtil.d(AppConfig.TAG, "Queried outbound traffic stats: $result")
        return result
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     * Tests with primary URL first, then falls back to alternative URL if needed.
     * Also fetches remote IP information if the delay test was successful.
     */
    private fun measureV2rayDelay(requestId: String) {
        val service = getService() ?: return
        if (!isRunning() || reloading.get()) {
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            return
        }

        connectionTestScope.coroutineContext.cancelChildren()
        connectionTestScope.launch {
            var time = -1L
            var errorStr = ""

            try {
                time = coreController.measureDelay(SettingsManager.getDelayTestUrl())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                errorStr = e.message?.substringAfter("\":").orEmpty()
            }
            if (time == -1L) {
                ensureActive()
                try {
                    time = coreController.measureDelay(SettingsManager.getDelayTestUrl(true))
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to measure delay", e)
                    errorStr = e.message?.substringAfter("\":").orEmpty()
                }
            }

            ensureActive()
            val initialResult = ConnectionTestResult(
                delayMillis = time,
                errorMessage = errorStr,
                country = null,
                ipAddress = null,
            )
            withContext(Dispatchers.Main.immediate) {
                if (isRunning()) {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, initialResult, requestId)
                    noteTunnel(time >= 0)
                    // Do not wait for the next regular probe: see soon whether it comes back.
                    if (time < 0 && watchdogFailures == 0 && !isSwitching()) scheduleProbe(ReconnectPolicy.VERIFY_DELAY_MS)
                } else {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
                    return@withContext
                }
            }

            if (time >= 0 && requestId != AppConfig.TIM3_CONNECT_CHECK) {
                val endpoint = SpeedtestManager.getRemoteIPInfo()
                if (endpoint != null && (endpoint.country != null || endpoint.ipAddress != null)) {
                    ensureActive()
                    val fullResult = ConnectionTestResult(
                        delayMillis = time,
                        errorMessage = errorStr,
                        country = endpoint.country,
                        ipAddress = endpoint.ipAddress,
                    )
                    withContext(Dispatchers.Main.immediate) {
                        if (isRunning()) {
                            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, fullResult, requestId)
                        }
                    }
                }
            }
        }.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            }
        }
    }

    /**
     * Gets the current service instance.
     * @return The current service instance, or null if not available.
     */
    private fun getService(): Service? {
        return serviceControl?.get()?.getService()
    }

    /**
     * Core callback handler implementation for handling V2Ray core events.
     * Handles startup, shutdown, socket protection, and status emission.
     */
    private class CoreCallback : CoreCallbackHandler {
        /**
         * Called when V2Ray core starts up.
         * @return 0 for success, any other value for failure.
         */
        override fun startup(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback startup")
            return 0
        }

        /**
         * Called when V2Ray core shuts down.
         * @return 0 for success, any other value for failure.
         */
        override fun shutdown(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback shutdown")
            return 0
        }

        /**
         * Called when V2Ray core emits status information.
         * @param l Status code.
         * @param s Status message.
         * @return Always returns 0.
         */
        override fun onEmitStatus(l: Long, s: String?): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback onEmitStatus $s")
            return 0
        }
    }

    /**
     * Process finder implementation for Xray core.
     * Uses ConnectivityManager to find the owning UID of a connection based on network parameters.
     */
    private class XrayProcessFinder(context: Context) : ProcessFinder {
        private val cm: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

        override fun findProcessByConnection(network: String, srcIP: String, srcPort: Long, destIP: String, destPort: Long): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1L
            if (cm == null) return -1L
            val proto = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return -1L
            }

            if (destIP.isBlank() || destPort == 0L) {
                LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to :$destPort, (no dest)")
                return -1L
            }

            return try {
                val uid = cm.getConnectionOwnerUid(
                    proto,
                    InetSocketAddress(srcIP, srcPort.toInt()),
                    InetSocketAddress(destIP, destPort.toInt())
                ).toLong()
                LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to $destIP:$destPort, uid=$uid")
                //LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to $destIP:$destPort, uid=$uid,${PackageUidResolver.uidToPackageName(uid.toString())}")

                uid
            } catch (_: Exception) {
                -1L
            }
        }
    }

    /**
     * Broadcast receiver for handling messages sent to the service.
     * Handles registration, service control, and screen events.
     */
    private class ReceiveMessageHandler : BroadcastReceiver() {
        /**
         * Handles received broadcast messages.
         * Processes service control messages and screen state changes.
         * @param ctx The context in which the receiver is running.
         * @param intent The intent being received.
         */
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = serviceControl?.get() ?: return
            when (intent?.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    if (isRunning()) {
                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, runningState())
                    } else {
                        MessageHelper.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_NOT_RUNNING, "")
                    }
                }

                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_STOP -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Stop service")
                    serviceControl.stopService()
                }

                AppConfig.MSG_STATE_RESTART -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Restart service")
                    // The UI and daemon run in separate processes, so acknowledge the active
                    // daemon before stopping it instead of relying on possibly stale UI state.
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK

                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.Default).launch {
                        try {
                            // TIM3Ray auto-switch: the stop keeps the session for the start below. The stop
                            // consumes the flag (in proxy-only and root mode it runs later, from onDestroy)
                            // and the next start clears it.
                            restarting = true
                            serviceControl.stopService()
                            delay(500L)
                            LauncherManager.startService(serviceControl.getService())
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    measureV2rayDelay(intent.getStringExtra("content").orEmpty())
                }

                AppConfig.MSG_TIM3_SETTINGS_CHANGED -> applyTim3Settings()
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen off")
                    NotificationManager.stopSpeedNotification()
                    onScreenStateChanged(false)
                }

                Intent.ACTION_SCREEN_ON -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen on")
                    NotificationManager.startSpeedNotification()
                    onScreenStateChanged(true)
                }
            }
        }
    }
}
