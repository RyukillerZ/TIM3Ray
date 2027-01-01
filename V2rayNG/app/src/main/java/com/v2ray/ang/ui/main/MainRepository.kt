package com.v2ray.ang.ui.main

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.core.AutoSwitchPolicy
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.core.MuxPolicy
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.GroupRules
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.settings.AutoSwitchViewModel
import com.v2ray.ang.ui.settings.DefaultAutoSwitchStore
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import java.util.concurrent.atomic.AtomicBoolean

class MainRepository(
    private val app: AngApplication
) : MainDataSource {

    private val localizedContext: Context
        get() = AppLocaleManager.localizedContext(app)

    private val closed = AtomicBoolean(false)

    // Probe results are finite and must remain lossless until the ViewModel coalesces them.
    private val mainServiceEventChannel = Channel<MainServiceEvent>(Channel.UNLIMITED)

    override val mainServiceEvent: Flow<MainServiceEvent> = mainServiceEventChannel.receiveAsFlow()

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val safeIntent = intent ?: return
            val requestId = safeIntent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
            val event = when (safeIntent.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING -> when (safeIntent.getStringExtra("content")) {
                    AppConfig.TIM3_STATE_STARTING -> MainServiceEvent.StateStarting
                    AppConfig.TIM3_STATE_UNCHECKED -> MainServiceEvent.StateRunning(works = null)
                    AppConfig.TIM3_STATE_NO_TRAFFIC -> MainServiceEvent.StateRunning(works = false)
                    else -> MainServiceEvent.StateRunning(works = true)
                }
                AppConfig.MSG_TIM3_TUNNEL ->
                    MainServiceEvent.TunnelChanged(works = safeIntent.getStringExtra("content") != AppConfig.TIM3_STATE_NO_TRAFFIC)
                AppConfig.MSG_TIM3_STARTING -> MainServiceEvent.StateStarting
                AppConfig.MSG_STATE_NOT_RUNNING -> MainServiceEvent.StateNotRunning
                AppConfig.MSG_STATE_START_SUCCESS -> MainServiceEvent.StateStartSuccess
                AppConfig.MSG_STATE_START_FAILURE -> MainServiceEvent.StateStartFailure(
                    safeIntent.getStringExtra("content")
                )

                AppConfig.MSG_STATE_STOP_SUCCESS ->
                    if (safeIntent.getStringExtra("content") == AppConfig.TIM3_STATE_RESTARTING) MainServiceEvent.StateStarting
                    else MainServiceEvent.StateStopSuccess
                AppConfig.MSG_TIM3_SERVER_SWITCHED -> MainServiceEvent.ServerSwitched
                AppConfig.MSG_MEASURE_DELAY_RESULT -> safeIntent
                    .serializable<ConnectionTestResult>("content")
                    ?.let { MainServiceEvent.MeasureDelayResult(it, requestId) }
                AppConfig.MSG_MEASURE_DELAY_CANCEL -> MainServiceEvent.MeasureDelayCancelled(requestId)

                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> safeIntent
                    .serializable<RealPingResult>("content")
                    ?.let { MainServiceEvent.MeasureConfigSuccess(it, requestId) }
                AppConfig.MSG_MEASURE_CONFIG_NOTIFY -> MainServiceEvent.MeasureConfigNotify(
                    safeIntent.getStringExtra("content").orEmpty(), requestId
                )

                AppConfig.MSG_MEASURE_CONFIG_FINISH -> MainServiceEvent.MeasureConfigFinish(
                    requestId
                )
                AppConfig.MSG_MEASURE_CONFIG_CANCEL -> MainServiceEvent.MeasureConfigCancelled(requestId)

                else -> null
            }
            event?.let { mainServiceEventChannel.trySend(it) }
        }
    }

    init {
        ContextCompat.registerReceiver(
            app,
            serviceReceiver,
            IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
            Utils.receiverFlags()
        )
        MessageHelper.sendMsg2Service(app, AppConfig.MSG_REGISTER_CLIENT, "")
    }

    override fun checkServiceState() {
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_REGISTER_CLIENT, "") { handled ->
            // Handled: the service answers with its state itself.
            if (!handled) mainServiceEventChannel.trySend(MainServiceEvent.ServiceAbsent)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching {
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_UNREGISTER_CLIENT, "")
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister service client", it)
        }
        runCatching {
            app.unregisterReceiver(serviceReceiver)
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister main service receiver", it)
        }
        mainServiceEventChannel.close()
    }

    override fun getSelectedSubscriptionId(): String =
        MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, "").orEmpty()

    override fun setSelectedSubscriptionId(id: String) {
        MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, id)
    }

    override fun getSelectServer(): String? = MmkvManager.getSelectServer()

    override fun setSelectServer(guid: String) = MmkvManager.setSelectServer(guid)

    private val autoSwitch = DefaultAutoSwitchStore(app)

    override fun homeFunctions(): HomeFunctions {
        val profiles = autoSwitch.profiles()
        return HomeFunctions(
            hasConfigs = profiles.isNotEmpty(),
            isBlockingAds = MmkvManager.decodeSettingsBool(AppConfig.PREF_TIM3_ADBLOCK, AppConfig.DEFAULT_TIM3_ADBLOCK),
            isAutoSwitchOn = autoSwitch.isEnabled(),
            isAutoSwitchReady = AutoSwitchViewModel.build(
                enabled = autoSwitch.isEnabled(),
                timeoutS = autoSwitch.timeoutS(),
                order = autoSwitch.order(),
                selectedGuid = autoSwitch.selectedGuid(),
                profiles = profiles,
            ).ready,
            isProxySharing = SettingsManager.isProxySharing(),
            isBatterySaverOn = SettingsManager.isBatterySaverOn(),
            isBatterySaverUsable = MmkvManager.getSelectServer()?.let { MmkvManager.decodeServerConfig(it) }
                ?.let { MuxPolicy.saverHelps(it.configType, it.network, it.flow) } ?: false,
            isShowingSpeed = MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED, false) && !SettingsManager.isNotificationHidden(),
        )
    }

    override fun setBlockAds(isOn: Boolean) {
        MmkvManager.encodeSettings(AppConfig.PREF_TIM3_ADBLOCK, isOn)
        LauncherManager.restartService(app)
    }

    override fun setBatterySaver(isOn: Boolean) {
        SettingsManager.setBatterySaver(isOn)
        LauncherManager.restartService(app)
    }

    override fun setAutoSwitch(isOn: Boolean) {
        autoSwitch.setEnabled(isOn)
        autoSwitch.notifyDaemon()
    }

    override fun describe(profile: ProfileItem): String = configDescription(profile)

    override fun connectedSince(): Long? = NotificationManager.connectedSince(app)

    override fun getConfirmRemove(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false)

    override fun getDoubleColumnDisplay(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)

    override fun getAdminMode(): Boolean = SettingsManager.isAdminMode()

    override fun isGroupAllDisplayEnabled(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_GROUP_ALL_DISPLAY)

    override fun getString(resId: Int): String = localizedContext.getString(resId)

    override fun getString(resId: Int, vararg formatArgs: Any): String =
        localizedContext.getString(resId, *formatArgs)

    override fun getSubscriptions(): List<SubscriptionCache> {
        val result = mutableListOf<SubscriptionCache>()
        if (isGroupAllDisplayEnabled()) {
            result += SubscriptionCache(
                guid = "",
                subscription = SubscriptionItem().apply {
                    remarks = localizedContext.getString(R.string.filter_config_all)
                }
            )
        }
        result += MmkvManager.decodeSubscriptions()
        return result
    }

    override fun getSubscriptionItem(id: String): SubscriptionItem? =
        MmkvManager.decodeSubscription(id)

    override fun createGroup(name: String): String = MmkvManager.createLocalGroup(name)

    override fun renameGroup(groupId: String, name: String): Boolean = MmkvManager.renameGroup(groupId, name)

    override fun deleteGroup(groupId: String) = SettingsManager.removeSubscriptionWithDefault(groupId)

    override fun moveServerToGroup(guid: String, groupId: String): Boolean =
        MmkvManager.moveServerToGroup(guid, groupId)

    override fun groupDeleteInfo(groupId: String): GroupRules.DeleteInfo? {
        val group = MmkvManager.decodeSubscription(groupId) ?: return null
        val guids = MmkvManager.decodeServerList(groupId)
        return GroupRules.deleteInfo(
            name = group.remarks,
            guids = guids,
            selectedGuid = MmkvManager.getSelectServer(),
            fingerprints = guids.map { guid -> MmkvManager.decodeServerConfig(guid)?.let { AutoSwitchPolicy.fingerprint(it) } },
            backupOrder = SettingsManager.getAutoSwitchOrder(),
        )
    }

    override fun getServerGuidList(groupId: String): List<String> =
        if (groupId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(groupId)
        }

    override fun decodeServerConfig(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)

    override fun decodeAffiliationInfo(guid: String): ServerAffiliationInfo? =
        MmkvManager.decodeServerAffiliationInfo(guid)

    override fun encodeServerList(guids: List<String>, groupId: String) =
        MmkvManager.encodeServerList(ArrayList(guids), groupId)

    override fun removeServer(guid: String) = MmkvManager.removeServer(guid)

    override fun removeAllServer(): Int = MmkvManager.removeAllServer()

    override fun removeInvalidServerByGuid(guid: String): Int =
        MmkvManager.removeInvalidServer(guid)

    override fun removeInvalidServersInGroup(groupId: String): Int =
        if (groupId.isEmpty()) {
            MmkvManager.removeInvalidServer("")
        } else {
            getServerGuidList(groupId).sumOf(::removeInvalidServerByGuid)
        }

    override fun clearAllTestDelayResults(guids: List<String>) =
        MmkvManager.clearAllTestDelayResults(guids)

    override fun sortByTestResultsForSub(subId: String) {
        AngConfigManager.sortByTestResultsForSub(subId)
    }

    override fun getSubsList(): List<String> = MmkvManager.decodeSubsList()

    override suspend fun importBatchConfig(
        server: String?,
        subscriptionId: String,
        updateUI: Boolean
    ): Pair<Int, Int> = AngConfigManager.importBatchConfig(server, subscriptionId, updateUI)

    override fun updateConfigViaSubAll(): SubscriptionUpdateResult =
        AngConfigManager.updateConfigViaSubAll()

    override fun updateConfigViaSub(subscriptionCache: SubscriptionCache): SubscriptionUpdateResult =
        AngConfigManager.updateConfigViaSub(subscriptionCache)

    override fun shareNonCustomConfigsToClipboard(guids: List<String>): Int =
        AngConfigManager.shareNonCustomConfigsToClipboard(app, guids)

    override fun share2QRCode(guid: String): android.graphics.Bitmap? =
        AngConfigManager.share2QRCode(guid)

    override fun share2Clipboard(guid: String): Boolean =
        AngConfigManager.share2Clipboard(app, guid) == 0

    override fun sendMsg2Service(msgId: Int, content: String) =
        MessageHelper.sendMsg2Service(app, msgId, content)

    override fun sendMsg2TestService(msg: TestServiceMessage, requestId: String?) =
        MessageHelper.sendMsg2TestService(app, msg, requestId)

    override fun cancelAllPing() {
        sendMsg2TestService(
            TestServiceMessage(key = AppConfig.MSG_MEASURE_CONFIG_CANCEL)
        )
    }

    override fun testCurrentServerRealPing(requestId: String) {
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_MEASURE_DELAY, requestId) { handled ->
            if (!handled) mainServiceEventChannel.trySend(MainServiceEvent.MeasureDelayCancelled(requestId))
        }
    }

    override fun syncSubscriptions() {
        SubscriptionUpdater.sync(app)
    }

    override fun initAssets() {
        SettingsManager.initAssets(app, app.assets)
    }
}
