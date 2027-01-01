package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import kotlinx.coroutines.flow.Flow
import java.io.Closeable

interface MainDataSource : Closeable {
    val mainServiceEvent: Flow<MainServiceEvent>

    /** TIM3Ray: asks the VPN process for its state; the answer (or its absence) arrives as an event. */
    fun checkServiceState()

    fun getSelectedSubscriptionId(): String
    fun setSelectedSubscriptionId(id: String)

    fun getSelectServer(): String?
    fun setSelectServer(guid: String)

    /** TIM3Ray: the functions shown on the Home screen. Reads every saved config, so not for the main thread. */
    fun homeFunctions(): HomeFunctions
    /** Saves the choice and restarts a running VPN with it. */
    fun setBlockAds(isOn: Boolean)
    /** Saves the choice, which stays until the user changes it, and restarts a running VPN with it. */
    fun setBatterySaver(isOn: Boolean)
    /** Saves the choice and tells a running VPN. */
    fun setAutoSwitch(isOn: Boolean)
    /** The text under a config's name. */
    fun describe(profile: ProfileItem): String
    /** When the running connection began, or null when that is not known. */
    fun connectedSince(): Long?

    fun getConfirmRemove(): Boolean
    fun getDoubleColumnDisplay(): Boolean
    /** TIM3Ray: hidden admin mode (shows the Logcat menu). */
    fun getAdminMode(): Boolean
    fun isGroupAllDisplayEnabled(): Boolean

    fun getString(resId: Int): String
    fun getString(resId: Int, vararg formatArgs: Any): String

    fun getSubscriptions(): List<SubscriptionCache>
    fun getSubscriptionItem(id: String): SubscriptionItem?

    fun getServerGuidList(groupId: String): List<String>
    fun decodeServerConfig(guid: String): ProfileItem?
    fun decodeAffiliationInfo(guid: String): ServerAffiliationInfo?

    fun encodeServerList(guids: List<String>, groupId: String)

    fun removeServer(guid: String)
    fun removeAllServer(): Int
    fun removeInvalidServerByGuid(guid: String): Int
    fun removeInvalidServersInGroup(groupId: String): Int

    fun clearAllTestDelayResults(guids: List<String>)
    fun sortByTestResultsForSub(subId: String)
    fun getSubsList(): List<String>

    suspend fun importBatchConfig(
        server: String?,
        subscriptionId: String,
        updateUI: Boolean
    ): Pair<Int, Int>

    fun updateConfigViaSubAll(): SubscriptionUpdateResult
    fun updateConfigViaSub(subscriptionCache: SubscriptionCache): SubscriptionUpdateResult

    fun shareNonCustomConfigsToClipboard(guids: List<String>): Int
    fun share2QRCode(guid: String): android.graphics.Bitmap?
    fun share2Clipboard(guid: String): Boolean

    fun sendMsg2Service(msgId: Int, content: String)
    fun sendMsg2TestService(msg: TestServiceMessage, requestId: String? = null)
    fun cancelAllPing()
    fun testCurrentServerRealPing(requestId: String)

    fun syncSubscriptions()

    /** TIM3Ray groups: a new group with a name only; returns its ID. */
    fun createGroup(name: String): String
    fun renameGroup(groupId: String, name: String): Boolean
    /** Deletes the group and its configs, as the subscription editor's delete does. */
    fun deleteGroup(groupId: String)
    fun moveServerToGroup(guid: String, groupId: String): Boolean
    /** What deleting [groupId] takes with it, for the confirmation; null if the group is gone. */
    fun groupDeleteInfo(groupId: String): com.v2ray.ang.handler.GroupRules.DeleteInfo?
    fun initAssets()
}
