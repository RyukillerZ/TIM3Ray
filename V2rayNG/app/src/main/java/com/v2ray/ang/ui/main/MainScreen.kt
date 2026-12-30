package com.v2ray.ang.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.hotspot.TetherPhase
import com.v2ray.ang.ui.TetherRoute
import com.v2ray.ang.ui.TetherViewModel
import com.v2ray.ang.ui.compose.ConfirmDialog
import com.v2ray.ang.ui.compose.QRCodeDialog
import com.v2ray.ang.util.Utils

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    tetherViewModel: TetherViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    val groups = uiState.groups
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val confirmRemove = uiState.confirmRemove
    val shareQRCodeBitmap = uiState.shareQRCodeBitmap

    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val closeSearch = {
        if (searchQuery.isNotEmpty()) onAction(MainAction.Search(""))
        searchQuery = ""
        showSearch = false
    }
    var isHotspotStarting by remember { mutableStateOf(false) }
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    // TIM3Ray groups: which group dialog is open (by group ID, so it survives recreation).
    var newGroupOpen by rememberSaveable { mutableStateOf(false) }
    var optionsGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var renameGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    val removeServer: (String, String) -> Unit = { guid, profileName ->
        if (confirmRemove) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName)
        } else {
            onAction(MainAction.RemoveServer(guid))
        }
    }

    val lazyListStates = remember { mutableStateMapOf<String, LazyListState>() }
    val lazyGridStates = remember { mutableStateMapOf<String, LazyGridState>() }

    LaunchedEffect(groups) {
        val validGroupIds = groups.map { it.id }.toSet()
        lazyListStates.keys.retainAll(validGroupIds)
        lazyGridStates.keys.retainAll(validGroupIds)
    }

    MainDialogs(
        showDelAllConfirm = showDelAllConfirm,
        onDismissDelAll = { showDelAllConfirm = false },
        onConfirmDelAll = { showDelAllConfirm = false; onAction(MainAction.RemoveAllServers) },
        showDelDuplicateConfirm = showDelDuplicateConfirm,
        onDismissDelDuplicate = { showDelDuplicateConfirm = false },
        onConfirmDelDuplicate = { showDelDuplicateConfirm = false; onAction(MainAction.RemoveDuplicateServers) },
        showDelInvalidConfirm = showDelInvalidConfirm,
        onDismissDelInvalid = { showDelInvalidConfirm = false },
        onConfirmDelInvalid = { showDelInvalidConfirm = false; onAction(MainAction.RemoveInvalidServers) },
        showRemoveConfirm = showRemoveConfirm,
        onDismissRemove = { showRemoveConfirm = null },
        onConfirmRemove = { guid -> showRemoveConfirm = null; onAction(MainAction.RemoveServer(guid)) }
    )

    if (shareTarget != null) {
        val (guid, profile, more) = shareTarget!!
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
            onMoveToGroup = { guid, profile ->
                onAction(MainAction.RequestMoveToGroup(guid, profile.remarks, profile.subscriptionId))
            },
        )
    }
    if (newGroupOpen) {
        GroupNameDialog(
            title = stringResource(R.string.tim3_group_new),
            initial = "",
            confirmText = stringResource(R.string.tim3_group_create),
            onConfirm = { name -> newGroupOpen = false; onAction(MainAction.CreateGroup(name)) },
            onDismiss = { newGroupOpen = false },
        )
    }
    // A group deleted meanwhile simply shows no dialog.
    optionsGroupId?.let { id -> groups.firstOrNull { it.id == id } }?.let { group ->
        val id = group.id
        run {
            GroupOptionsDialog(
                groupName = group.remarks,
                onSelected = { option ->
                    optionsGroupId = null
                    when (option) {
                        GroupOption.Rename -> renameGroupId = id
                        GroupOption.Delete -> onAction(MainAction.RequestDeleteGroup(id))
                    }
                },
                onDismiss = { optionsGroupId = null },
            )
        }
    }
    renameGroupId?.let { id -> groups.firstOrNull { it.id == id } }?.let { group ->
        val id = group.id
        run {
            GroupNameDialog(
                title = stringResource(R.string.tim3_group_rename),
                initial = group.remarks,
                confirmText = stringResource(R.string.action_ok),
                onConfirm = { name -> renameGroupId = null; onAction(MainAction.RenameGroup(id, name)) },
                onDismiss = { renameGroupId = null },
            )
        }
    }
    uiState.groupDelete?.let { prompt ->
        GroupDeleteDialog(
            prompt = prompt,
            onConfirm = { onAction(MainAction.DeleteGroup(prompt.groupId)) },
            onDismiss = { onAction(MainAction.DismissDeleteGroup) },
        )
    }
    uiState.moveToGroup?.let { prompt -> MoveToGroupDialog(prompt, onAction) }
    if (shareQRCodeBitmap != null) {
        QRCodeDialog(bitmap = shareQRCodeBitmap, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
    }
    val startFailureReport = uiState.startFailureReport
    if (startFailureReport != null) {
        val context = LocalContext.current
        ConfirmDialog(
            title = stringResource(R.string.tim3_start_failure_title),
            message = startFailureReport,
            confirmText = stringResource(R.string.logcat_copy),
            dismissText = stringResource(R.string.action_close),
            onConfirm = {
                Utils.setClipboard(context, startFailureReport)
                onAction(MainAction.DismissStartFailure)
            },
            onDismiss = { onAction(MainAction.DismissStartFailure) }
        )
    }

    // A connect error comes first: the promo waits (stays in state, not yet counted as seen) until
    // the user has read and closed the error, instead of covering it.
    val promo = uiState.promo
    if (promo != null && startFailureReport == null) {
        PromoDialog(promo = promo, preloaded = uiState.promoImage, onAction = onAction)
    }

    val tab = uiState.tab
    val tether by tetherViewModel.state.collectAsStateWithLifecycle()
    HotspotStartedFromHome(tether, isWatched = isHotspotStarting) { needsScreen ->
        isHotspotStarting = false
        if (needsScreen) onAction(MainAction.SelectTab(MainTab.HOTSPOT))
    }

    BackHandler(enabled = tab != MainTab.HOME) {
        if (showSearch) closeSearch() else onAction(MainAction.SelectTab(MainTab.HOME))
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            MainTabBar(selected = tab, onSelect = { next ->
                if (next != MainTab.CONFIG) closeSearch()
                onAction(MainAction.SelectTab(next))
            })
        },
    ) { innerPadding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            when (tab) {
                MainTab.HOME -> HomeScreen(
                    uiState = uiState,
                    isLoading = isLoading,
                    tether = tether,
                    onAction = onAction,
                    onOpenAutoSwitch = { onNavigate(MainDestination.AutoSwitch) },
                    onTapHotspot = {
                        when (hotspotTap(tether, uiState.functions.isProxySharing)) {
                            HotspotTap.START -> {
                                isHotspotStarting = true
                                tetherViewModel.start()
                            }
                            HotspotTap.STOP -> tetherViewModel.stop()
                            HotspotTap.OPEN -> onAction(MainAction.SelectTab(MainTab.HOTSPOT))
                        }
                    },
                )

                MainTab.CONFIG -> ConfigScreen(
                    uiState = uiState,
                    isLoading = isLoading,
                    mainViewModel = mainViewModel,
                    showSearch = showSearch,
                    searchQuery = searchQuery,
                    lazyListStates = lazyListStates,
                    lazyGridStates = lazyGridStates,
                    onSearchQueryChange = { query ->
                        searchQuery = query
                        onAction(MainAction.Search(query))
                    },
                    onSearchClose = closeSearch,
                    onSearchToggle = { show -> showSearch = show },
                    onAction = onAction,
                    onMoreMenuAction = { action ->
                        when (action) {
                            MainMoreMenuAction.NewGroup -> newGroupOpen = true
                            MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                            MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                            MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                            MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                            MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                            MainMoreMenuAction.LocateSelected -> onAction(MainAction.LocateSelectedServer)
                            MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                            MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                            MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
                            MainMoreMenuAction.UpdateSubscriptions -> onAction(MainAction.UpdateSubscriptions)
                        }
                    },
                    onOpenServerMenu = { guid, profile -> shareTarget = Triple(guid, profile, true) },
                    onOpenGroupMenu = { group -> optionsGroupId = group.id },
                    onAddGroup = { newGroupOpen = true },
                )

                MainTab.HOTSPOT -> TetherRoute(
                    viewModel = tetherViewModel,
                    title = stringResource(R.string.tim3_tab_hotspot),
                    onBackClick = null,
                    onOpenProxyHotspot = { onNavigate(MainDestination.Hotspot) },
                )

                MainTab.MORE -> MoreScreen(showLogcat = uiState.adminMode, onNavigate = onNavigate)
            }
        }
    }
}

/** Watches a hotspot that was started from the Home screen until it is on or has ended. */
@Composable
private fun HotspotStartedFromHome(
    tether: TetherViewModel.UiState,
    isWatched: Boolean,
    onSettled: (needsScreen: Boolean) -> Unit,
) {
    var hasRun by remember(isWatched) { mutableStateOf(false) }
    LaunchedEffect(isWatched, tether.status) {
        if (!isWatched) return@LaunchedEffect
        val phase = tether.status.phase
        when {
            phase == TetherPhase.ON || phase == TetherPhase.WAITING -> onSettled(false)
            phase.isRunning -> hasRun = true
            hasRun -> onSettled(needsHotspotScreen(tether.status.end))
        }
    }
}
