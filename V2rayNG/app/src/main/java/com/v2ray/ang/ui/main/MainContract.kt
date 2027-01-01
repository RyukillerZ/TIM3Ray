package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget

/** Locale-neutral state formatted only when it reaches the main UI. */
sealed interface MainStatus {
    data object Disconnected : MainStatus
    data object Connecting : MainStatus
    data object Connected : MainStatus
    data object StartFailed : MainStatus
    data object Testing : MainStatus
    data class TestProgress(val progress: String) : MainStatus
    data class ConnectionTest(val result: ConnectionTestResult) : MainStatus
}

/**
 * Main UI state
 */
data class MainUiState(
    /** TIM3Ray: the open part of the main screen. */
    val tab: MainTab = MainTab.HOME,
    /** TIM3Ray: what [selectedGuid] stands for, or null when no config is chosen. */
    val selectedConfig: SelectedConfig? = null,
    /** TIM3Ray: when this connection began (wall clock), or null when not connected or not known. */
    val connectedSince: Long? = null,
    val functions: HomeFunctions = HomeFunctions(),
    val groups: List<GroupMapItem> = emptyList(),
    val selectedGroupId: String = "",
    val selectedGuid: String? = null,
    val isRunning: Boolean = false,
    /** TIM3Ray: what the connect button shows; [isRunning] is its [ConnectPhase.isRunning]. */
    val connectPhase: ConnectPhase = ConnectPhase.IDLE,
    val isTesting: Boolean = false,
    val status: MainStatus = MainStatus.Disconnected,
    val locateTarget: LocateTarget? = null,
    val confirmRemove: Boolean = false,
    val doubleColumnDisplay: Boolean = false,
    /** TIM3Ray: hidden admin mode; the drawer shows Logcat only while this is on. */
    val adminMode: Boolean = false,
    val shareQRCodeBitmap: android.graphics.Bitmap? = null,
    /** TIM3Ray: full text of the last failed start, shown in a dialog until dismissed. */
    val startFailureReport: String? = null,
    /** TIM3Ray: the in-app promo to show now, or null when there is none. */
    val promo: com.v2ray.ang.dto.PromoConfig? = null,
    /** TIM3Ray: the promo picture, downloaded before the popup opens (null = none, or load by URL). */
    val promoImage: com.v2ray.ang.dto.PromoImage? = null,
    /** TIM3Ray groups: the group waiting for delete confirmation, with what it holds. */
    val groupDelete: GroupDeletePrompt? = null,
    /** TIM3Ray groups: the config being moved and the groups it can go to. */
    val moveToGroup: MoveToGroupPrompt? = null,
)

/** TIM3Ray groups: a config to move, and the groups offered (may be empty). */
data class MoveToGroupPrompt(val guid: String, val configName: String, val targets: List<GroupMapItem>)

/** TIM3Ray groups: a delete waiting for confirmation. */
data class GroupDeletePrompt(val groupId: String, val info: com.v2ray.ang.handler.GroupRules.DeleteInfo)

/**
 * All possible user interaction intents
 */
sealed interface MainAction {
    data class SelectTab(val tab: MainTab) : MainAction
    /** Applies at once: a running VPN restarts, as it does after a change in Settings. */
    data class SetBlockAds(val isOn: Boolean) : MainAction
    data class SetAutoSwitch(val isOn: Boolean) : MainAction
    data class SetBatterySaver(val isOn: Boolean) : MainAction
    data object Initialize : MainAction
    data object RefreshGroups : MainAction
    data object ToggleService : MainAction
    data object TestCurrentServer : MainAction
    data object TestAllServers : MainAction
    data object TestRealAllServers : MainAction
    data object CancelTesting : MainAction
    data object RemoveAllServers : MainAction
    data object RemoveDuplicateServers : MainAction
    data object RemoveInvalidServers : MainAction
    data object SortByTestResults : MainAction
    data object UpdateSubscriptions : MainAction
    data class UpdateGroupSubscription(val groupId: String) : MainAction
    data object ExportAll : MainAction

    data object ImportQRcode : MainAction
    data object ImportClipboard : MainAction
    data object ImportConfigLocal : MainAction
    data class ImportManually(val type: Int) : MainAction
    data object RestartService : MainAction
    data object PromoShown : MainAction
    data object PromoClosed : MainAction
    data object PromoClicked : MainAction
    /** The main screen came back to the foreground (e.g. reopened from recents). */
    data object AppForeground : MainAction
    data object LocateSelectedServer : MainAction

    data class SelectGroup(val groupId: String) : MainAction
    data class SelectServer(val guid: String) : MainAction
    data class RemoveServer(val guid: String) : MainAction
    data class EditServer(val guid: String, val profile: com.v2ray.ang.dto.entities.ProfileItem) : MainAction
    data class Search(val query: String) : MainAction
    data class ShareQRCode(val guid: String) : MainAction
    data class ShareClipboard(val guid: String) : MainAction
    data class ShareFullContent(val guid: String) : MainAction
    data object DismissQRCodeDialog : MainAction
    data object DismissStartFailure : MainAction
    data class OpenSubscriptionLink(val url: String) : MainAction

    data class ImportBatchConfig(val configText: String) : MainAction

    data object LocateHandled : MainAction

    // TIM3Ray groups
    data class CreateGroup(val name: String) : MainAction
    data class RenameGroup(val groupId: String, val name: String) : MainAction
    /** Looks up what the group holds, then asks for confirmation (see [MainUiState.groupDelete]). */
    data class RequestDeleteGroup(val groupId: String) : MainAction
    data class DeleteGroup(val groupId: String) : MainAction
    data object DismissDeleteGroup : MainAction
    /** Works out the groups [guid] can move to, then shows them (see [MainUiState.moveToGroup]). */
    data class RequestMoveToGroup(val guid: String, val configName: String, val currentGroupId: String?) : MainAction
    data object DismissMoveToGroup : MainAction
    data class MoveServerToGroup(val guid: String, val groupId: String, val groupName: String) : MainAction
}
