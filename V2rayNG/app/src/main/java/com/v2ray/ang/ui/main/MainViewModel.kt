package com.v2ray.ang.ui.main

import android.app.Application
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.GroupRules
import com.v2ray.ang.handler.PromoDecision
import com.v2ray.ang.handler.PromoManager
import com.v2ray.ang.handler.StatsPinger
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.matchesPattern
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.SubscriptionInfoParser
import com.v2ray.ang.ui.base.BaseViewModel
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.PatternSyntaxException

private fun applyTestDelayResults(
    servers: List<ServersCache>,
    updates: Map<String, Long>,
): List<ServersCache> = servers.map { server ->
    val delayMillis = updates[server.guid]
    if (delayMillis == null || delayMillis == server.testDelayMillis) {
        server
    } else {
        server.copy(testDelayMillis = delayMillis)
    }
}

private fun applyTestDelayResultsToRows(
    rows: List<ServerRowUiModel>,
    updates: Map<String, Long>,
): List<ServerRowUiModel> = rows.map { row ->
    val delayMillis = updates[row.guid]
    if (delayMillis == null || delayMillis == row.testDelayMillis) {
        row
    } else {
        row.copy(testDelayMillis = delayMillis)
    }
}

class MainViewModel(
    application: Application,
    private val dataSource: MainDataSource
) : BaseViewModel(application) {

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val preloadDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // ---------- UI state ----------
    private val _uiState = MutableStateFlow(
        MainUiState(
            selectedGroupId = dataSource.getSelectedSubscriptionId(),
            selectedGuid = dataSource.getSelectServer(),
            confirmRemove = dataSource.getConfirmRemove(),
            doubleColumnDisplay = dataSource.getDoubleColumnDisplay(),
            adminMode = dataSource.getAdminMode()
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // ---------- Keyword filtering ----------
    @Volatile
    private var keywordFilter: String = ""
    private var filterJob: Job? = null

    // ---------- Groups & cache ----------
    private val cacheMutex = Mutex()
    private val groupDataCache = mutableMapOf<String, List<ServersCache>>()
    private val groupUiFlows = ConcurrentHashMap<String, MutableStateFlow<ServerGroupUiState>>()
    private val groupServerFlows = ConcurrentHashMap<String, StateFlow<List<ServersCache>>>()
    private val groupLoadMutexes = ConcurrentHashMap<String, Mutex>()
    private val serverOrderPersistenceJobs = mutableMapOf<String, Job>()

    private var setupGroupJob: Job? = null
    private var preloadJob: Job? = null
    private var selectedGroupLoadJob: Job? = null
    private var reloadJob: Job? = null
    private var testResultFlushJob: Job? = null
    private val pendingTestResults = linkedMapOf<String, Long>()

    private val testRequests = MainTestRequests()
    private var bulkTestJob: Job? = null

    private val initialPageReady = CompletableDeferred<Unit>()

    // ---------- Service events ----------
    init {
        collectServiceEvents()
        setupGroupTab()
    }

    private fun collectServiceEvents() {
        viewModelScope.launch {
            dataSource.mainServiceEvent.collect { event ->
                handleServiceEvent(event)
            }
        }
    }

    private fun handleServiceEvent(event: MainServiceEvent) {
        when (event) {
            is MainServiceEvent.StateRunning -> {
                onTunnel(event.works)
                readConnectedSince()
                // The VPN is already on (screen opened while connected, or the tunnel came back):
                // the promo can be fetched through it now. Once per screen session.
                requestPromo(PromoSession.Event.VPN_RUNNING)
                countPhoneIfDue()
            }
            is MainServiceEvent.TunnelChanged -> if (uiState.value.isRunning) onTunnel(event.works)
            MainServiceEvent.StateNotRunning -> onConnectEvent(ConnectPhasePolicy.Event.NOT_RUNNING, clearTestingText = false)
            MainServiceEvent.StateStarting -> onConnectEvent(ConnectPhasePolicy.Event.STARTING)
            MainServiceEvent.ServiceAbsent -> onConnectEvent(ConnectPhasePolicy.Event.SERVICE_ABSENT, clearTestingText = false)
            MainServiceEvent.StateStartSuccess -> {
                onConnectEvent(ConnectPhasePolicy.Event.STARTED)
                beginCheck()
                _uiState.update { it.copy(connectedSince = it.connectedSince ?: System.currentTimeMillis()) }
                // A new connect: the promo may show again (its frequency rule still decides).
                requestPromo(PromoSession.Event.NEW_CONNECT)
                countPhoneIfDue()
            }

            is MainServiceEvent.StateStartFailure -> {
                // TIM3Ray: a core error is too long for a toast, so it goes to a dialog with a Copy button.
                val report = StartFailureReport.build(
                    message = event.message,
                    appVersion = BuildConfig.VERSION_NAME,
                    distribution = BuildConfig.DISTRIBUTION,
                    androidRelease = Build.VERSION.RELEASE.orEmpty(),
                    sdkInt = Build.VERSION.SDK_INT,
                    device = "${Build.MANUFACTURER} ${Build.MODEL}",
                )
                if (report != null) {
                    _uiState.update { it.copy(startFailureReport = report) }
                } else {
                    toastError(R.string.toast_services_failure)
                }
                onConnectEvent(ConnectPhasePolicy.Event.FAILED)
            }

            MainServiceEvent.StateStopSuccess -> onConnectEvent(ConnectPhasePolicy.Event.STOPPED)
            MainServiceEvent.ServerSwitched -> refreshSelectedGuid()
            is MainServiceEvent.MeasureDelayResult -> {
                if (!uiState.value.isRunning) return
                onPingResult(event.result)
            }

            is MainServiceEvent.MeasureConfigSuccess -> {
                val request = testRequests.bulk?.takeIf { it.id == event.requestId } ?: return
                queueTestResult(event.result, request)
            }

            is MainServiceEvent.MeasureConfigNotify -> {
                if (event.requestId == testRequests.bulk?.id) {
                    _uiState.update { it.copy(status = MainStatus.TestProgress(event.progress)) }
                }
            }

            is MainServiceEvent.MeasureConfigFinish -> {
                val request = testRequests.bulk?.takeIf { it.id == event.requestId } ?: return
                val scheduledFlush = testResultFlushJob
                testResultFlushJob = viewModelScope.launch {
                    scheduledFlush?.cancelAndJoin()
                    if (testRequests.bulk?.id != request.id) return@launch
                    flushPendingTestResults(request)
                    onTestsFinished(request.id)
                }
            }

            is MainServiceEvent.MeasureDelayCancelled -> onPingCancelled()

            is MainServiceEvent.MeasureConfigCancelled -> {
                if (testRequests.completeBulk(event.requestId) != null) {
                    cancelPendingTestResults()
                    resetTestStatus()
                }
            }
        }
    }

    private fun queueTestResult(result: RealPingResult, request: MainTestRequests.Bulk) {
        pendingTestResults[result.guid] = result.delayMillis
        if (testResultFlushJob?.isActive == true) return

        testResultFlushJob = viewModelScope.launch {
            while (pendingTestResults.isNotEmpty()) {
                delay(TEST_RESULT_FLUSH_INTERVAL_MS)
                flushPendingTestResults(request)
            }
        }
    }

    private suspend fun flushPendingTestResults(request: MainTestRequests.Bulk) {
        if (pendingTestResults.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return

        val updates = cacheMutex.withLock {
            val drained = pendingTestResults.toMap()
            pendingTestResults.clear()
            groupDataCache[request.groupId]?.let { cached ->
                groupDataCache[request.groupId] = applyTestDelayResults(cached, drained)
            }
            drained
        }
        if (updates.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return
        mutableServerGroupState(request.groupId).update { current ->
            current.copy(
                servers = applyTestDelayResults(current.servers, updates),
                rows = applyTestDelayResultsToRows(current.rows, updates),
            )
        }
    }

    internal fun formatStatus(status: MainStatus): String = when (status) {
        MainStatus.Disconnected -> dataSource.getString(R.string.connection_not_connected)
        MainStatus.Connecting -> dataSource.getString(R.string.tim3_connection_connecting)
        MainStatus.StartFailed -> dataSource.getString(R.string.tim3_connection_failed)
        MainStatus.Connected -> dataSource.getString(R.string.connection_connected)
        MainStatus.Testing -> dataSource.getString(R.string.connection_test_testing)
        is MainStatus.TestProgress -> dataSource.getString(
            R.string.connection_running_task_left,
            status.progress
        )

        is MainStatus.ConnectionTest -> formatConnectionTestResult(status.result)
    }

    private fun formatConnectionTestResult(result: ConnectionTestResult): String {
        val status = if (result.delayMillis >= 0) {
            val delay = dataSource.getString(R.string.server_test_delay_value, result.delayMillis)
            dataSource.getString(R.string.connection_test_available, delay)
        } else {
            val detail = result.errorMessage.ifBlank {
                dataSource.getString(R.string.connection_test_empty_message)
            }
            dataSource.getString(R.string.connection_test_error, detail)
        }

        if (result.delayMillis < 0 || (result.country == null && result.ipAddress == null)) {
            return status
        }

        val unknown = dataSource.getString(R.string.value_unknown)
        return "$status\n(${result.country ?: unknown}) ${result.ipAddress ?: unknown}"
    }

    // ---------- Public state accessors ----------
    fun serversForGroup(groupId: String): StateFlow<List<ServersCache>> =
        groupServerFlows.computeIfAbsent(groupId) {
            val groupState = mutableServerGroupState(groupId)
            groupState
                .map { it.servers }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                    initialValue = groupState.value.servers,
                )
        }

    internal fun serverGroupState(groupId: String): StateFlow<ServerGroupUiState> =
        mutableServerGroupState(groupId).asStateFlow()

    private fun mutableServerGroupState(groupId: String): MutableStateFlow<ServerGroupUiState> =
        groupUiFlows.computeIfAbsent(groupId) { MutableStateFlow(ServerGroupUiState()) }

    private fun currentServers(): List<ServersCache> =
        mutableServerGroupState(uiState.value.selectedGroupId).value.servers

    // ---------- Action handler ----------
    fun onAction(action: MainAction) {
        when (action) {
            is MainAction.SelectTab -> _uiState.update { it.copy(tab = action.tab) }
            is MainAction.SetBlockAds -> setHomeFunction("save ad blocking", { it.copy(isBlockingAds = action.isOn) }) {
                dataSource.setBlockAds(action.isOn)
            }
            is MainAction.SetAutoSwitch -> setHomeFunction("save auto-switch", { it.copy(isAutoSwitchOn = action.isOn) }) {
                dataSource.setAutoSwitch(action.isOn)
            }
            is MainAction.SetBatterySaver -> setHomeFunction("save Battery saver", { it.copy(isBatterySaverOn = action.isOn) }) {
                dataSource.setBatterySaver(action.isOn)
            }
            MainAction.Initialize -> initialize()
            MainAction.RefreshGroups -> setupGroupTab(forceRefresh = true)
            MainAction.TestAllServers -> testAllRealPing(true)
            MainAction.TestRealAllServers -> testAllRealPing()
            MainAction.CancelTesting -> cancelAllPing()
            MainAction.RemoveAllServers -> removeAllServerAsync()
            MainAction.RemoveDuplicateServers -> removeDuplicateServerAsync()
            MainAction.RemoveInvalidServers -> removeInvalidServerAsync()
            MainAction.SortByTestResults -> sortByTestResultsAsync()
            MainAction.UpdateSubscriptions -> importConfigViaSub(uiState.value.selectedGroupId)
            is MainAction.UpdateGroupSubscription -> importConfigViaSub(action.groupId)
            MainAction.ExportAll -> exportAllAsync()
            is MainAction.SelectGroup -> subscriptionIdChanged(action.groupId)
            is MainAction.SelectServer -> updateSelectedGuid(action.guid)
            is MainAction.RemoveServer -> removeServerAndRefresh(action.guid)
            is MainAction.Search -> filterConfig(action.query)
            is MainAction.ImportBatchConfig -> importBatchConfig(action.configText)
            MainAction.LocateHandled -> consumeLocateTarget()
            is MainAction.ShareQRCode -> {
                val bitmap = dataSource.share2QRCode(action.guid)
                _uiState.update { it.copy(shareQRCodeBitmap = bitmap) }
            }

            MainAction.DismissQRCodeDialog -> {
                _uiState.update { it.copy(shareQRCodeBitmap = null) }
            }

            MainAction.DismissStartFailure -> {
                _uiState.update { it.copy(startFailureReport = null) }
            }

            is MainAction.CreateGroup -> createGroup(action.name)
            is MainAction.RenameGroup -> renameGroup(action.groupId, action.name)
            is MainAction.RequestDeleteGroup -> requestDeleteGroup(action.groupId)
            is MainAction.DeleteGroup -> deleteGroup(action.groupId)
            MainAction.DismissDeleteGroup -> _uiState.update { it.copy(groupDelete = null) }
            is MainAction.RequestMoveToGroup -> requestMoveToGroup(action.guid, action.configName, action.currentGroupId)
            MainAction.DismissMoveToGroup -> _uiState.update { it.copy(moveToGroup = null) }
            is MainAction.MoveServerToGroup -> moveServerToGroup(action.guid, action.groupId, action.groupName)

            MainAction.PromoShown -> onPromoShown()
            MainAction.PromoClosed -> onPromoClosed()
            MainAction.PromoClicked -> onPromoClicked()
            MainAction.AppForeground -> onAppForeground()

            MainAction.ToggleService,
            MainAction.TestCurrentServer,
            MainAction.ImportQRcode,
            MainAction.ImportClipboard,
            MainAction.ImportConfigLocal,
            is MainAction.ImportManually,
            MainAction.RestartService,
            MainAction.LocateSelectedServer,
            is MainAction.EditServer,
            is MainAction.ShareClipboard,
            is MainAction.ShareFullContent,
            is MainAction.OpenSubscriptionLink -> {
                // Handled by Activity via its onAction lambda
            }
        }
    }

    // ---------- Initialization ----------
    fun initialize() {
        viewModelScope.launch(preloadDispatcher) {
            try {
                initialPageReady.await()
                delay(32)
                dataSource.initAssets()
                dataSource.syncSubscriptions()
                // No promo check here: it runs once the VPN is up (StateRunning / StateStartSuccess),
                // so it never pops before connecting and never depends on internet outside the VPN.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Main background initialization failed", error)
            }
        }
    }

    fun refreshUiSettings() {
        _uiState.update {
            it.copy(
                confirmRemove = dataSource.getConfirmRemove(),
                doubleColumnDisplay = dataSource.getDoubleColumnDisplay(),
                adminMode = dataSource.getAdminMode()
            )
        }
        refreshHome()
    }

    // ---------- TIM3Ray Home screen ----------
    private var homeJob: Job? = null

    /** Reads the chosen config and the functions again; the newest call wins. */
    private fun refreshHome() {
        homeJob?.cancel()
        homeJob = viewModelScope.launch(ioDispatcher) {
            try {
                val guid = dataSource.getSelectServer()
                val config = guid?.let { dataSource.decodeServerConfig(it) }
                    ?.let { SelectedConfig(guid, it.remarks, dataSource.describe(it)) }
                val functions = dataSource.homeFunctions()
                ensureActive()
                _uiState.update { it.copy(selectedConfig = config, functions = functions) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Home: failed to read the chosen config (component=tim3-home)", error)
            }
        }
    }

    /** Shows the choice at once and saves it; what could not be saved goes back to what is stored. */
    private fun setHomeFunction(operation: String, change: (HomeFunctions) -> HomeFunctions, save: () -> Unit) {
        _uiState.update { it.copy(functions = change(it.functions)) }
        viewModelScope.launch(ioDispatcher) {
            try {
                save()
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Home: failed to $operation (component=tim3-home)", error)
                toastError(R.string.tim3_toast_setting_not_saved)
                refreshHome()
            }
        }
    }

    /** The screen was opened while connected, so it did not see the connection begin. */
    private fun readConnectedSince() {
        if (_uiState.value.connectedSince != null) return
        viewModelScope.launch(ioDispatcher) {
            val since = dataSource.connectedSince() ?: return@launch
            _uiState.update { if (it.isRunning && it.connectedSince == null) it.copy(connectedSince = since) else it }
        }
    }

    // ---------- In-app promo ----------
    /** True once the current promo's "seen" event has been sent, so it is reported at most once. */
    private var promoSeenSent = false

    /** When to check for a promo (VPN up, new connect, back from recents); see [PromoSession]. */
    private val promoSession = PromoSession()

    /**
     * The screen came back to the foreground. Reopening from recents while the VPN keeps running
     * neither re-creates this screen nor reconnects, so a user who never fully closes the app is
     * checked again here (only while connected, at most every 30 minutes).
     */
    private fun onAppForeground() {
        requestPromo(PromoSession.Event.FOREGROUND)
        // The hotspot widget or a tile may have changed what the Home screen shows.
        refreshHome()
        // The VPN process can end without a message (killed by the system), so do not trust an old
        // "connected" when the screen comes back. One broadcast, no polling.
        if (_uiState.value.connectPhase != ConnectPhase.IDLE) dataSource.checkServiceState()
    }

    private fun requestPromo(event: PromoSession.Event) {
        val state = _uiState.value
        if (promoSession.request(event, System.currentTimeMillis(), state.isRunning, state.promo != null)) {
            triggerPromo()
        }
    }

    /** VPN is up: let the phone counter ping through the tunnel if not done today (see StatsPinger.pingIfDue). */
    private fun countPhoneIfDue() {
        viewModelScope.launch(ioDispatcher) { StatsPinger.pingIfDue() }
    }

    /** Launch a promo check (the service events run outside a suspend scope). */
    private fun triggerPromo() {
        viewModelScope.launch(ioDispatcher) { loadPromo() }
    }

    private suspend fun loadPromo() {
        if (_uiState.value.promo != null) return
        if (!promoSession.tryStart(System.currentTimeMillis())) return
        try {
            val dismissed = withContext(ioDispatcher) { PromoManager.dismissedId() }
            val lastShown = withContext(ioDispatcher) { PromoManager.lastShown() }
            // Retry a few times with a short gap: right after connect the tunnel may still be
            // settling (route/DNS not ready), so a single GET can fail even though the server is
            // reachable a moment later. Bounded, so it never drains the battery.
            var promo = withContext(ioDispatcher) { PromoManager.fetch() }
            var attempt = 1
            while (promo == null && attempt < PROMO_FETCH_ATTEMPTS && !promoSession.shownThisSession) {
                delay(PROMO_FETCH_RETRY_MS)
                promo = withContext(ioDispatcher) { PromoManager.fetch() }
                attempt++
            }
            val now = System.currentTimeMillis()
            val zoneOffset = TimeZone.getDefault().getOffset(now).toLong()
            if (PromoDecision.shouldShow(promo, dismissed, lastShown, now, zoneOffset)) {
                // Mark handled only when we actually show one, so a failed attempt (returns null)
                // still lets the next connect or return to the app try again.
                promoSession.markShown()
                promoSeenSent = false
                // Get the picture/GIF first (cache, else tunnel then direct) and only then open the
                // popup, so text, picture and countdown appear together. If it cannot be fetched in
                // time, the popup still opens and the picture falls back to loading by URL.
                val imageUrl = promo?.image?.takeIf { it.isNotBlank() }
                val image = if (imageUrl == null) null else withContext(ioDispatcher) {
                    PromoManager.fetchImage(imageUrl)
                }
                _uiState.update { it.copy(promo = promo, promoImage = image) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogUtil.e(AppConfig.TAG, "Promo check failed (component=tim3-promo)", error)
        } finally {
            // A connect that arrived while this check was still retrying gets its own run now.
            if (promoSession.finish()) triggerPromo()
        }
    }

    private fun onPromoShown() {
        val promo = _uiState.value.promo ?: return
        val id = promo.id ?: return
        if (promoSeenSent) return
        promoSeenSent = true
        val shownAt = System.currentTimeMillis()
        viewModelScope.launch(ioDispatcher) {
            // Remember the showing first (local, instant) so once/daily/weekly hold even offline.
            PromoManager.setLastShown(id, shownAt)
            PromoManager.sendEvent(id, PromoDecision.TYPE_SEEN)
        }
    }

    private fun onPromoClosed() {
        val id = _uiState.value.promo?.id
        _uiState.update { it.copy(promo = null, promoImage = null) }
        if (id != null) {
            viewModelScope.launch(ioDispatcher) {
                PromoManager.sendEvent(id, PromoDecision.TYPE_CLOSE)
                PromoManager.setDismissed(id)
            }
        }
    }

    /** User tapped the promo's link button: count a click, dismiss, and let the UI open the link. */
    private fun onPromoClicked() {
        val id = _uiState.value.promo?.id
        _uiState.update { it.copy(promo = null, promoImage = null) }
        if (id != null) {
            viewModelScope.launch(ioDispatcher) {
                PromoManager.sendEvent(id, PromoDecision.TYPE_CLICK)
                PromoManager.setDismissed(id)
            }
        }
    }

    // ---------- Group & server loading ----------
    private suspend fun buildServersCache(guids: List<String>): List<ServersCache> =
        guids.mapNotNull { guid ->
            currentCoroutineContext().ensureActive()
            val profile = dataSource.decodeServerConfig(guid) ?: return@mapNotNull null
            val affiliation = dataSource.decodeAffiliationInfo(guid)
            ServersCache(
                guid = guid,
                profile = profile.copy(),
                testDelayMillis = affiliation?.testDelayMillis ?: 0L
            )
        }

    private suspend fun loadGroup(
        groupId: String,
        forceRefresh: Boolean = false
    ): List<ServersCache> {
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        return loadMutex.withLock {
            if (!forceRefresh) {
                cacheMutex.withLock { groupDataCache[groupId]?.let { return@withLock it } }
            }
            val servers = buildServersCache(dataSource.getServerGuidList(groupId))
            currentCoroutineContext().ensureActive()
            cacheMutex.withLock { groupDataCache[groupId] = servers }
            servers
        }
    }

    private fun applyKeywordFilter(servers: List<ServersCache>): List<ServersCache> {
        val keyword = keywordFilter.trim()
        if (keyword.isEmpty()) return servers
        val regex = try {
            Regex(keyword, RegexOption.IGNORE_CASE)
        } catch (_: PatternSyntaxException) {
            return servers
        }
        return servers.filter { cache ->
            val profile = cache.profile
            profile.remarks.matchesPattern(regex, keyword) ||
                    profile.description.orEmpty().matchesPattern(regex, keyword) ||
                    profile.server.orEmpty().matchesPattern(regex, keyword) ||
                    profile.configType.name.matchesPattern(regex, keyword)
        }
    }

    private fun updateGroupUi(groupId: String, servers: List<ServersCache>) {
        val filteredServers = applyKeywordFilter(servers)
        mutableServerGroupState(groupId).value = ServerGroupUiState(
            servers = filteredServers,
            rows = buildServerRows(groupId, filteredServers)
        )
    }

    private fun buildServerRows(groupId: String, servers: List<ServersCache>): List<ServerRowUiModel> {
        val subscriptionRemarks = if (groupId.isEmpty()) {
            servers.asSequence()
                .map { it.profile.subscriptionId }
                .filter { it.isNotEmpty() }
                .distinct()
                .associateWith { subscriptionId ->
                    dataSource.getSubscriptionItem(subscriptionId)?.remarks.orEmpty()
                }
        } else {
            emptyMap()
        }
        return servers.map { server ->
            buildServerRowUiModel(
                server = server,
                subscriptionRemarks = subscriptionRemarks[server.profile.subscriptionId].orEmpty()
            )
        }
    }

    fun getSubscriptions(): List<SubscriptionCache> = dataSource.getSubscriptions()

    private fun resolveSelectedGroup(groups: List<GroupMapItem>): String {
        val current = uiState.value.selectedGroupId
        val resolved = when {
            groups.isEmpty() -> ""
            groups.any { it.id == current } -> current
            else -> groups.first().id
        }
        if (resolved != current) {
            dataSource.setSelectedSubscriptionId(resolved)
        }
        return resolved
    }

    private fun radialPreloadOrder(groups: List<GroupMapItem>, selectedIndex: Int): List<String> {
        if (groups.isEmpty()) return emptyList()
        val result = ArrayList<String>((groups.size - 1).coerceAtLeast(0))
        for (distance in 1 until groups.size) {
            val right = selectedIndex + distance
            val left = selectedIndex - distance
            if (right in groups.indices) result += groups[right].id
            if (left in groups.indices) result += groups[left].id
        }
        return result
    }

    fun setupGroupTab(forceRefresh: Boolean = false): Job {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()

        return viewModelScope.launch(ioDispatcher) {
            try {
                if (forceRefresh) {
                    cacheMutex.withLock { groupDataCache.clear() }
                }
                val groups = dataSource.getSubscriptions().map {
                    GroupMapItem(
                        id = it.guid,
                        remarks = it.subscription.remarks,
                        usageInfo = it.subscription.usageInfo?.let { info ->
                            SubscriptionInfoParser.withWebPageFallback(info, it.subscription.url)
                        },
                        hasUrl = it.subscription.url.isNotBlank(),
                    )
                }
                val selectedGroup = resolveSelectedGroup(groups)
                val validIds = groups.mapTo(HashSet()) { it.id }
                groupUiFlows.keys.removeAll { it !in validIds }
                groupServerFlows.keys.removeAll { it !in validIds }
                groupLoadMutexes.keys.removeAll { it !in validIds }

                _uiState.update {
                    it.copy(
                        groups = groups,
                        selectedGroupId = selectedGroup,
                        selectedGuid = dataSource.getSelectServer(),
                    )
                }
                refreshHome()
                groups.forEach { mutableServerGroupState(it.id) }

                if (groups.isEmpty()) {
                    cacheMutex.withLock { groupDataCache.clear() }
                    return@launch
                }

                val selectedServers = loadGroup(selectedGroup, forceRefresh)
                updateGroupUi(selectedGroup, selectedServers)

                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }

                val selectedIndex =
                    groups.indexOfFirst { it.id == selectedGroup }.coerceAtLeast(0)
                val preloadOrder = radialPreloadOrder(groups, selectedIndex)
                preloadJob = viewModelScope.launch(preloadDispatcher) {
                    preloadOrder.forEach { groupId ->
                        ensureActive()
                        delay(32)
                        val servers = loadGroup(groupId, forceRefresh)
                        updateGroupUi(groupId, servers)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to set up group tabs", error)
            } finally {
                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }
            }
        }.also { setupGroupJob = it }
    }

    // ---------- Business actions (coroutine-based) ----------
    private fun importBatchConfig(configText: String) {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val (count, countSub) = dataSource.importBatchConfig(
                        configText, uiState.value.selectedGroupId, true
                    )
                    when {
                        count > 0 -> {
                            toast(dataSource.getString(R.string.title_import_config_count, count))
                            setupGroupTab(forceRefresh = true)
                        }

                        countSub > 0 -> setupGroupTab(forceRefresh = true)
                        else -> toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to import batch config", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun importConfigViaSub(subId: String) {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val result = if (subId.isEmpty()) {
                        dataSource.updateConfigViaSubAll()
                    } else {
                        val item = dataSource.getSubscriptionItem(subId) ?: return@withContext
                        dataSource.updateConfigViaSub(SubscriptionCache(subId, item))
                    }
                    when {
                        result.successCount + result.failureCount + result.skipCount == 0 ->
                            toast(R.string.title_update_subscription_no_subscription)

                        result.successCount > 0 && result.failureCount + result.skipCount == 0 ->
                            toast(
                                getQuantityString(
                                    R.plurals.title_update_config_count,
                                    result.configCount,
                                    result.configCount,
                                )
                            )

                        else ->
                            toast(dataSource.getString(R.string.title_update_subscription_result, result.configCount, result.successCount, result.failureCount, result.skipCount))
                    }
                    if (result.configCount > 0) {
                        setupGroupTab(forceRefresh = true)
                        refreshSelectedGuid()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Subscription update failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun exportAllAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val groupId = uiState.value.selectedGroupId
                    val list = if (groupId.isEmpty() && keywordFilter.isEmpty()) {
                        dataSource.getServerGuidList("")
                    } else {
                        currentServers().map { it.guid }
                    }
                    val ret = dataSource.shareNonCustomConfigsToClipboard(list)
                    if (ret > 0) {
                        toast(dataSource.getString(R.string.title_export_config_count, ret))
                    } else {
                        toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Export failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeAllServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count =
                        if (uiState.value.selectedGroupId.isEmpty() && keywordFilter.isEmpty()) {
                            dataSource.removeAllServer()
                        } else {
                            val guids = currentServers().map { it.guid }
                            guids.forEach { dataSource.removeServer(it) }
                            guids.size
                        }
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                    }
                    setupGroupTab(forceRefresh = true)
                    toast(dataSource.getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete all failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeDuplicateServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val seen = HashSet<ProfileItem>()
                    val duplicates = ArrayList<String>()
                    currentServers().forEach { server ->
                        val profile = server.profile
                        if (!profile.configType.isComplexType()) {
                            val identity = profile.duplicateIdentity()
                            if (!seen.add(identity)) duplicates += server.guid
                        }
                    }
                    duplicates.forEach { dataSource.removeServer(it) }
                    setupGroupTab(forceRefresh = true)
                    toast(dataSource.getString(R.string.title_del_duplicate_config_count, duplicates.size))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete duplicate failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count = removeInvalidServerInternal()
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                        setupGroupTab(forceRefresh = true)
                    }
                    toast(dataSource.getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete invalid failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerInternal(): Int {
        val visibleServersOnly =
            uiState.value.selectedGroupId.isNotEmpty() || keywordFilter.isNotBlank()
        return if (visibleServersOnly) {
            currentServers().sumOf { server ->
                dataSource.removeInvalidServerByGuid(server.guid)
            }
        } else {
            dataSource.removeInvalidServersInGroup("")
        }
    }

    private fun sortByTestResultsAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    sortByTestResultsInternal()
                    cacheMutex.withLock { groupDataCache.clear() }
                    setupGroupTab(forceRefresh = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Sort by test results failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun sortByTestResultsInternal() {
        val subs = if (uiState.value.selectedGroupId.isEmpty()) {
            dataSource.getSubsList()
        } else {
            listOf(uiState.value.selectedGroupId)
        }
        subs.forEach { dataSource.sortByTestResultsForSub(it) }
    }

    fun subscriptionIdChanged(id: String) {
        if (_uiState.value.groups.none { it.id == id }) return
        mutableServerGroupState(id)
        if (uiState.value.selectedGroupId != id) {
            dataSource.setSelectedSubscriptionId(id)
            _uiState.update { it.copy(selectedGroupId = id) }
        }
        selectedGroupLoadJob?.cancel()
        selectedGroupLoadJob = viewModelScope.launch(ioDispatcher) {
            try {
                updateGroupUi(id, loadGroup(id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to load selected group: $id", error)
            }
        }
    }

    fun reloadServerList() {
        val groupId = uiState.value.selectedGroupId
        selectedGroupLoadJob?.cancel()
        selectedGroupLoadJob = viewModelScope.launch(ioDispatcher) {
            updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
        }
    }

    fun reloadAllGroups(groupIds: List<String>) {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch(preloadDispatcher) {
            val selected = uiState.value.selectedGroupId
            val order = buildList {
                if (selected in groupIds) add(selected)
                addAll(groupIds.filter { it != selected })
            }
            order.forEachIndexed { index, groupId ->
                ensureActive()
                if (index > 0) delay(32)
                updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
            }
        }
    }

    fun filterConfig(keyword: String) {
        if (keyword == keywordFilter) return
        keywordFilter = keyword
        filterJob?.cancel()
        filterJob = viewModelScope.launch(defaultDispatcher) {
            delay(300)
            val snapshot = cacheMutex.withLock { groupDataCache.toMap() }
            ensureActive()
            snapshot.forEach { (groupId, servers) ->
                ensureActive()
                updateGroupUi(groupId, servers)
            }
        }
    }

    fun updateSelectedGuid(guid: String) {
        dataSource.setSelectServer(guid)
        _uiState.update { it.copy(selectedGuid = guid) }
        refreshHome()
    }

    fun refreshSelectedGuid() {
        _uiState.update { it.copy(selectedGuid = dataSource.getSelectServer()) }
        refreshHome()
    }

    fun removeServerAndRefresh(guid: String) {
        if (guid == uiState.value.selectedGuid) {
            toast(R.string.toast_action_not_allowed)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            dataSource.removeServer(guid)
            cacheMutex.withLock { groupDataCache.clear() }
            setupGroupTab(forceRefresh = true).join()
        }
    }

    // ---------- TIM3Ray groups ----------

    private fun createGroup(rawName: String) {
        val name = GroupRules.cleanName(rawName) ?: return toastError(R.string.tim3_group_name_empty)
        viewModelScope.launch(ioDispatcher) {
            try {
                val id = dataSource.createGroup(name)
                setupGroupTab(forceRefresh = true).join()
                subscriptionIdChanged(id)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Groups: could not create a group", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun renameGroup(groupId: String, rawName: String) {
        val name = GroupRules.cleanName(rawName) ?: return toastError(R.string.tim3_group_name_empty)
        viewModelScope.launch(ioDispatcher) {
            try {
                if (!dataSource.renameGroup(groupId, name)) toastError(R.string.toast_failure)
                setupGroupTab(forceRefresh = true).join()
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Groups: could not rename group (id=$groupId)", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun requestDeleteGroup(groupId: String) {
        viewModelScope.launch(ioDispatcher) {
            val info = try {
                dataSource.groupDeleteInfo(groupId)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Groups: could not read group (id=$groupId)", e)
                null
            }
            if (info == null) {
                toastError(R.string.toast_failure)
            } else {
                _uiState.update { it.copy(groupDelete = GroupDeletePrompt(groupId, info)) }
            }
        }
    }

    private fun deleteGroup(groupId: String) {
        _uiState.update { it.copy(groupDelete = null) }
        viewModelScope.launch(ioDispatcher) {
            try {
                dataSource.deleteGroup(groupId)
                cacheMutex.withLock { groupDataCache.clear() }
                setupGroupTab(forceRefresh = true).join()
                refreshSelectedGuid()
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Groups: could not delete group (id=$groupId)", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun requestMoveToGroup(guid: String, configName: String, currentGroupId: String?) {
        val groups = uiState.value.groups
        viewModelScope.launch(Dispatchers.Default) {
            val current = currentGroupId?.ifBlank { null } ?: AppConfig.DEFAULT_SUBSCRIPTION_ID
            val allowed = GroupRules.moveTargets(groups.map { GroupRules.Group(it.id, it.remarks, it.hasUrl) }, current)
                .map { it.id }.toSet()
            val targets = groups.filter { it.id in allowed }
            _uiState.update { it.copy(moveToGroup = MoveToGroupPrompt(guid, configName, targets)) }
        }
    }

    private fun moveServerToGroup(guid: String, groupId: String, groupName: String) {
        _uiState.update { it.copy(moveToGroup = null) }
        viewModelScope.launch(ioDispatcher) {
            val moved = try {
                dataSource.moveServerToGroup(guid, groupId)
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Groups: could not move config (guid=$guid, target=$groupId)", e)
                false
            }
            cacheMutex.withLock { groupDataCache.clear() }
            setupGroupTab(forceRefresh = true).join()
            if (moved) {
                toast(dataSource.getString(R.string.tim3_move_to_group_done, groupName))
            } else {
                toastError(R.string.toast_failure)
            }
        }
    }

    fun moveServer(groupId: String, fromPosition: Int, toPosition: Int) {
        val groupState = mutableServerGroupState(groupId).value
        val servers = groupState.servers.toMutableList()
        if (!servers.moveItem(fromPosition, toPosition)) return
        val rows = groupState.rows.toMutableList()
        rows.moveItem(fromPosition, toPosition)
        val guids = servers.map { it.guid }
        mutableServerGroupState(groupId).value = ServerGroupUiState(servers, rows)
        // A drag emits several moves; serialize writes so an older order cannot overwrite a newer one.
        val previousPersistenceJob = serverOrderPersistenceJobs[groupId]
        serverOrderPersistenceJobs[groupId] = viewModelScope.launch(ioDispatcher) {
            previousPersistenceJob?.join()
            dataSource.encodeServerList(guids, groupId)
            cacheMutex.withLock { groupDataCache[groupId] = servers }
        }
    }

    // ---------- Testing ----------
    fun cancelAllPing() {
        bulkTestJob?.cancel()
        bulkTestJob = null
        testRequests.cancelBulk()
        testRequests.invalidateCurrent()
        cancelPendingTestResults()
        resetTestStatus()
        dataSource.cancelAllPing()
    }

    private fun resetTestStatus() {
        _uiState.update {
            it.copy(
                isTesting = testRequests.isTesting,
                status = if (testRequests.isTesting) MainStatus.Testing
                else statusFor(it.connectPhase)
            )
        }
    }

    fun testAllRealPing(onlyTcp: Boolean = false) {
        cancelAllPing()
        val groupId = uiState.value.selectedGroupId
        val servers = currentServers()
        if (servers.isEmpty()) {
            return
        }
        val serverGuids = servers.map { it.guid }
        mutableServerGroupState(groupId).update { current ->
            current.copy(
                servers = current.servers.map { server ->
                    if (server.testDelayMillis == 0L) server
                    else server.copy(testDelayMillis = 0L)
                },
                rows = current.rows.map { row ->
                    if (row.testDelayMillis == 0L) row
                    else row.copy(testDelayMillis = 0L)
                }
            )
        }
        val request = testRequests.beginBulk(groupId)
        val message = TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START,
            subscriptionId = groupId,
            serverGuids = if (keywordFilter.isNotEmpty()) serverGuids else emptyList(),
            onlyTcp = onlyTcp
        )
        _uiState.update {
            it.copy(
                isTesting = true,
                status = MainStatus.Testing
            )
        }
        bulkTestJob = viewModelScope.launch {
            withContext(ioDispatcher) {
                dataSource.clearAllTestDelayResults(serverGuids)
                val resetGuids = serverGuids.toHashSet()
                cacheMutex.withLock {
                    groupDataCache[groupId]?.let { cached ->
                        groupDataCache[groupId] = cached.map { server ->
                            if (server.guid !in resetGuids || server.testDelayMillis == 0L) server
                            else server.copy(testDelayMillis = 0L)
                        }
                    }
                }
            }
            dataSource.sendMsg2TestService(message, request.id)
        }
    }

    private fun cancelPendingTestResults() {
        testResultFlushJob?.cancel()
        testResultFlushJob = null
        pendingTestResults.clear()
    }

    fun testCurrentServerRealPing() {
        if (!uiState.value.isRunning) return
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        dataSource.testCurrentServerRealPing("")
    }

    private fun onTestsFinished(requestId: String) {
        if (testRequests.completeBulk(requestId) == null) return
        resetTestStatus()
        viewModelScope.launch(ioDispatcher) {
            cacheMutex.withLock { groupDataCache.clear() }
            reloadAllGroups(_uiState.value.groups.map { it.id })
        }
    }

    fun triggerLocateSelectedServer() {
        val selected = dataSource.getSelectServer() ?: return
        val profile = dataSource.decodeServerConfig(selected) ?: return
        val groupId = profile.subscriptionId
        if (_uiState.value.groups.none { it.id == groupId }) return
        viewModelScope.launch(ioDispatcher) {
            updateGroupUi(groupId, loadGroup(groupId))
            if (_uiState.value.selectedGroupId != groupId) {
                dataSource.setSelectedSubscriptionId(groupId)
            }
            val target = LocateTarget(groupId, selected)
            _uiState.update {
                it.copy(selectedGroupId = groupId, locateTarget = target)
            }
        }
    }

    private fun consumeLocateTarget() {
        _uiState.update { it.copy(locateTarget = null) }
    }

    // ---------- Running state ----------
    /** The user pressed Start here; the service's own messages take it from there. */
    fun onConnectRequested() = onConnectEvent(ConnectPhasePolicy.Event.REQUESTED)

    private var connectingSince = 0L
    private var connectingJob: Job? = null

    private fun onConnectEvent(event: ConnectPhasePolicy.Event, clearTestingText: Boolean = true) {
        val before = _uiState.value.connectPhase
        val phase = ConnectPhasePolicy.next(before, event, SystemClock.elapsedRealtime() - connectingSince)
        val running = phase.isRunning
        if (phase != ConnectPhase.CHECKING) endCheck()
        if (!running || clearTestingText) testRequests.invalidateCurrent()
        if (phase != ConnectPhase.CONNECTING) {
            connectingJob?.cancel()
            connectingJob = null
        } else if (before != ConnectPhase.CONNECTING) {
            watchConnecting()
        }
        _uiState.update { state ->
            state.copy(
                isRunning = running,
                connectPhase = phase,
                connectedSince = state.connectedSince.takeIf { running },
                isTesting = testRequests.isTesting,
                status = if (!clearTestingText && before == phase) state.status else statusFor(phase)
            )
        }
    }

    // ── TIM3Ray: is the config carrying anything? One request right after connecting, none of our own later. ──
    private var checkJob: Job? = null
    private var checkTries = 0
    private var checkBegan = 0L

    private fun beginCheck() {
        checkTries = 0
        check(afterMs = 0L)
    }

    private fun check(afterMs: Long) {
        checkJob?.cancel()
        checkJob = viewModelScope.launch {
            kotlinx.coroutines.delay(afterMs)
            checkTries++
            checkBegan = SystemClock.elapsedRealtime()
            dataSource.testCurrentServerRealPing(AppConfig.TIM3_CONNECT_CHECK)
            kotlinx.coroutines.delay(ConnectPhasePolicy.CHECK_LIMIT_MS)
            onConnectEvent(ConnectPhasePolicy.Event.NO_TRAFFIC)
        }
    }

    private fun endCheck() {
        checkJob?.cancel()
        checkJob = null
    }

    /** What the service knows about the tunnel; null: nobody has looked yet, so this screen does. */
    private fun onTunnel(works: Boolean?) {
        val before = _uiState.value.connectPhase
        // This screen's own check may still try again; it decides.
        if (works == false && before == ConnectPhase.CHECKING) return
        onConnectEvent(
            when (works) {
                null -> ConnectPhasePolicy.Event.UNCHECKED
                true -> ConnectPhasePolicy.Event.WORKS
                false -> ConnectPhasePolicy.Event.NO_TRAFFIC
            },
            clearTestingText = false,
        )
        if (works == null && !before.isRunning) beginCheck()
    }

    private fun onPingResult(result: ConnectionTestResult) {
        val works = result.delayMillis >= 0
        val isCheck = _uiState.value.connectPhase == ConnectPhase.CHECKING
        val took = SystemClock.elapsedRealtime() - checkBegan
        if (isCheck && !works && ConnectPhasePolicy.checksAgain(checkTries, took)) {
            return check(ConnectPhasePolicy.CHECK_AGAIN_AFTER_MS)
        }
        onConnectEvent(if (works) ConnectPhasePolicy.Event.WORKS else ConnectPhasePolicy.Event.NO_TRAFFIC, clearTestingText = false)
        // The test of a whole list has the line to itself.
        if (testRequests.bulk == null) _uiState.update { it.copy(isTesting = false, status = MainStatus.ConnectionTest(result)) }
    }

    /** The core was reloading, or the VPN stopped: there will be no answer. */
    private fun onPingCancelled() {
        val state = _uiState.value
        when {
            state.connectPhase != ConnectPhase.CHECKING ->
                if (state.status == MainStatus.Testing) _uiState.update { it.copy(isTesting = testRequests.isTesting, status = statusFor(it.connectPhase)) }

            ConnectPhasePolicy.checksAgain(checkTries, tookMs = null) -> check(ConnectPhasePolicy.CHECK_AGAIN_AFTER_MS)
            else -> onConnectEvent(ConnectPhasePolicy.Event.NO_TRAFFIC)
        }
    }

    /** Bounds the time the button can stay on "Connecting" (see [ConnectPhasePolicy.CHECK_AT_MS]). */
    private fun watchConnecting() {
        connectingSince = SystemClock.elapsedRealtime()
        connectingJob?.cancel()
        connectingJob = viewModelScope.launch {
            var waited = 0L
            for (at in ConnectPhasePolicy.CHECK_AT_MS) {
                kotlinx.coroutines.delay(at - waited)
                waited = at
                dataSource.checkServiceState()
            }
        }
    }

    private fun statusFor(phase: ConnectPhase): MainStatus = when (phase) {
        ConnectPhase.IDLE -> MainStatus.Disconnected
        ConnectPhase.CONNECTING, ConnectPhase.CHECKING -> MainStatus.Connecting
        ConnectPhase.CONNECTED, ConnectPhase.NO_INTERNET -> MainStatus.Connected
        ConnectPhase.FAILED -> MainStatus.StartFailed
    }

    override fun onCleared() {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()
        reloadJob?.cancel()
        filterJob?.cancel()
        cancelAllPing()
        dataSource.close()
        super.onCleared()
    }

    // ---------- Factory ----------
    class Factory(private val application: Application, private val dataSource: MainDataSource) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(application, dataSource) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    private companion object {
        const val TEST_RESULT_FLUSH_INTERVAL_MS = 500L

        /** Promo fetch: up to this many tries, this far apart, to ride out a settling tunnel. */
        const val PROMO_FETCH_ATTEMPTS = 4
        const val PROMO_FETCH_RETRY_MS = 2500L
    }
}
