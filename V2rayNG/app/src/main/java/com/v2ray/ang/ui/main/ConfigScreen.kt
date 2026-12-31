package com.v2ray.ang.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.entities.ProfileItem
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** TIM3Ray: the configs, by group. */
@Composable
internal fun ConfigScreen(
    uiState: MainUiState,
    isLoading: Boolean,
    mainViewModel: MainViewModel,
    showSearch: Boolean,
    searchQuery: String,
    lazyListStates: MutableMap<String, LazyListState>,
    lazyGridStates: MutableMap<String, LazyGridState>,
    onSearchQueryChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onSearchToggle: (Boolean) -> Unit,
    onAction: (MainAction) -> Unit,
    onMoreMenuAction: (MainMoreMenuAction) -> Unit,
    onOpenServerMenu: (String, ProfileItem) -> Unit,
    onOpenGroupMenu: (GroupMapItem) -> Unit,
    onAddGroup: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        MainTopBar(
            isLoading = isLoading,
            showSearch = showSearch,
            searchQuery = searchQuery,
            onSearchQueryChange = onSearchQueryChange,
            onSearchClose = onSearchClose,
            onSearchToggle = onSearchToggle,
            onAction = onAction,
            onMoreMenuAction = onMoreMenuAction,
        )
        val status = uiState.status
        // The test of the whole list was started here, so its progress is told here.
        if (uiState.isTesting && (status is MainStatus.TestProgress || status is MainStatus.Testing)) {
            Text(
                text = mainViewModel.formatStatus(status),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        // The pager starts on the selected group, so it is only made once the groups are known.
        if (uiState.groups.isNotEmpty()) {
            GroupPager(
                uiState = uiState,
                mainViewModel = mainViewModel,
                searchQuery = searchQuery,
                lazyListStates = lazyListStates,
                lazyGridStates = lazyGridStates,
                onAction = onAction,
                onOpenServerMenu = onOpenServerMenu,
                onOpenGroupMenu = onOpenGroupMenu,
                onAddGroup = onAddGroup,
            )
        }
    }
}

@Composable
private fun GroupPager(
    uiState: MainUiState,
    mainViewModel: MainViewModel,
    searchQuery: String,
    lazyListStates: MutableMap<String, LazyListState>,
    lazyGridStates: MutableMap<String, LazyGridState>,
    onAction: (MainAction) -> Unit,
    onOpenServerMenu: (String, ProfileItem) -> Unit,
    onOpenGroupMenu: (GroupMapItem) -> Unit,
    onAddGroup: () -> Unit,
) {
    val groups = uiState.groups
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = groups.indexOfFirst { it.id == uiState.selectedGroupId }.coerceAtLeast(0),
        pageCount = { groups.size.coerceAtLeast(1) }
    )

    LaunchedEffect(groups, uiState.selectedGroupId) {
        val selectedIndex = groups.indexOfFirst { it.id == uiState.selectedGroupId }
            .takeIf { it >= 0 } ?: 0
        if (!pagerState.isScrollInProgress && pagerState.settledPage != selectedIndex) {
            pagerState.scrollToPage(selectedIndex)
        }
    }

    val latestGroups by rememberUpdatedState(groups)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val currentGroups = latestGroups
                if (page in currentGroups.indices) {
                    onAction(MainAction.SelectGroup(currentGroups[page].id))
                }
            }
    }

    if (groups.size > 1) {
        GroupTabBar(
            groups = groups,
            selectedTabIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex),
            mainViewModel = mainViewModel,
            onTabClick = { targetIndex ->
                scope.launch {
                    pagerState.navigateToPageOptimized(
                        targetPage = targetIndex,
                        animateAdjacentPage = true
                    )
                }
            },
            onTabLongClick = onOpenGroupMenu,
            onAddGroup = onAddGroup,
        )
    }

    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        userScrollEnabled = true,
        beyondViewportPageCount = 1,
        key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
    ) { page ->
        val group = groups.getOrNull(page) ?: return@HorizontalPager

        GroupPagerPage(
            groupId = group.id,
            mainViewModel = mainViewModel,
            selectedGuid = uiState.selectedGuid,
            isConnected = uiState.connectPhase == ConnectPhase.CONNECTED,
            locateTarget = uiState.locateTarget,
            doubleColumnDisplay = uiState.doubleColumnDisplay,
            searchQuery = searchQuery,
            lazyListStates = lazyListStates,
            lazyGridStates = lazyGridStates,
            onSelectServer = { guid -> onAction(MainAction.SelectServer(guid)) },
            onMoreServer = onOpenServerMenu,
            usageInfo = group.usageInfo,
            groupTitle = group.remarks,
            onOpenLink = { url -> onAction(MainAction.OpenSubscriptionLink(url)) },
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
        )
    }
}
