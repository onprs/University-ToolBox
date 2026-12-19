package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.LockedToolCard
import io.github.onprs.universitytoolbox.feature.pocketuni.api.PocketUniNavKey
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketUniHomeScreen(viewModel: PocketUniHomeViewModel, onNavigate: (PocketUniNavKey) -> Unit, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (msg != null) {
            val resolved = msg.resolve(context)
            if (resolved.isNotBlank()) {
                snackbarHostState.showSnackbar(resolved)
            }
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            PocketUniHomeTopBar(
                state = state,
                onBack = onBack,
                onOpenAccounts = { onNavigate(PocketUniNavKey.Accounts) },
                onCalibrateClock = viewModel::calibrateClock,
                onRefresh = viewModel::refreshCurrentTab,
            )
        },
        bottomBar = {
            if (state.isAllowed && state.selectedAccount != null) {
                PocketUniHomeBottomBar(
                    selectedTab = state.selectedTab,
                    onSelectTab = viewModel::selectTab,
                )
            }
        },
        floatingActionButton = {
            val activeAccount = state.selectedAccount
            if (state.isAllowed && activeAccount != null && state.selectedTab == PocketUniHomeTab.GRAB) {
                FloatingActionButton(
                    onClick = { onNavigate(PocketUniNavKey.GrabConfig(accountId = activeAccount.id)) },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.pocketuni_nav_new_grab),
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        PocketUniHomeContent(
            state = state,
            viewModel = viewModel,
            onNavigate = onNavigate,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PocketUniHomeTopBar(
    state: PocketUniHomeUiState,
    onBack: () -> Unit,
    onOpenAccounts: () -> Unit,
    onCalibrateClock: () -> Unit,
    onRefresh: () -> Unit,
) {
    TopAppBar(
        title = { Text(text = stringResource(R.string.pocketuni_tool_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.pocketuni_nav_back),
                )
            }
        },
        actions = {
            if (state.isAllowed && state.selectedAccount != null) {
                IconButton(onClick = onCalibrateClock, enabled = !state.isCalibratingClock) {
                    Icon(
                        imageVector = Icons.Outlined.AccessTime,
                        contentDescription = stringResource(R.string.pocketuni_nav_calibrate_clock),
                    )
                }
                if (state.selectedTab != PocketUniHomeTab.GRAB) {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.pocketuni_nav_refresh),
                        )
                    }
                }
            }
            IconButton(onClick = onOpenAccounts) {
                Icon(
                    imageVector = Icons.Outlined.ManageAccounts,
                    contentDescription = stringResource(R.string.pocketuni_nav_accounts),
                )
            }
        },
    )
}

@Composable
private fun PocketUniHomeBottomBar(selectedTab: PocketUniHomeTab, onSelectTab: (PocketUniHomeTab) -> Unit) {
    NavigationBar {
        NavigationBarItem(
            selected = selectedTab == PocketUniHomeTab.ACTIVITIES,
            onClick = { onSelectTab(PocketUniHomeTab.ACTIVITIES) },
            icon = { Icon(Icons.Outlined.Explore, contentDescription = null) },
            label = { Text(stringResource(R.string.pocketuni_tab_activities)) },
        )
        NavigationBarItem(
            selected = selectedTab == PocketUniHomeTab.MINE,
            onClick = { onSelectTab(PocketUniHomeTab.MINE) },
            icon = { Icon(Icons.AutoMirrored.Outlined.EventNote, contentDescription = null) },
            label = { Text(stringResource(R.string.pocketuni_tab_mine)) },
        )
        NavigationBarItem(
            selected = selectedTab == PocketUniHomeTab.CREDITS,
            onClick = { onSelectTab(PocketUniHomeTab.CREDITS) },
            icon = { Icon(Icons.Outlined.EmojiEvents, contentDescription = null) },
            label = { Text(stringResource(R.string.pocketuni_tab_credits)) },
        )
        NavigationBarItem(
            selected = selectedTab == PocketUniHomeTab.GRAB,
            onClick = { onSelectTab(PocketUniHomeTab.GRAB) },
            icon = { Icon(Icons.Outlined.Bolt, contentDescription = null) },
            label = { Text(stringResource(R.string.pocketuni_tab_grab)) },
        )
    }
}

@Composable
private fun PocketUniHomeContent(
    state: PocketUniHomeUiState,
    viewModel: PocketUniHomeViewModel,
    onNavigate: (PocketUniNavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.isAllowed) {
        Box(modifier = modifier.padding(ToolboxSpacing.medium)) {
            LockedToolCard(
                toolTitle = stringResource(R.string.pocketuni_tool_title),
                toolDescription = stringResource(R.string.pocketuni_tool_description),
                requiredTier = LicenseTier.STANDARD,
            )
        }
        return
    }
    val account = state.selectedAccount
    if (account == null) {
        EmptyStateView(
            title = stringResource(R.string.pocketuni_no_account_title),
            description = stringResource(R.string.pocketuni_no_account_desc),
            icon = Icons.Outlined.AccountCircle,
            actionLabel = stringResource(R.string.pocketuni_action_add_account),
            onAction = { onNavigate(PocketUniNavKey.Accounts) },
            modifier = modifier,
        )
        return
    }

    Column(modifier = modifier) {
        if (state.accounts.size > 1) {
            AccountSwitchStrip(
                accounts = state.accounts,
                selectedId = account.id,
                onSelect = viewModel::selectAccount,
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.selectedTab) {
                PocketUniHomeTab.ACTIVITIES -> PocketUniActivitiesTab(
                    state = state,
                    onSearchChange = viewModel::updateSearchKeyword,
                    onSearchSubmit = { viewModel.refreshActivities(resetPage = true) },
                    onUpdateFilters = viewModel::updateActivityFilters,
                    onLoadMore = { viewModel.refreshActivities(resetPage = false) },
                    onOpenActivity = { id, title ->
                        onNavigate(PocketUniNavKey.ActivityDetail(account.id, id, title))
                    },
                )
                PocketUniHomeTab.MINE -> PocketUniMineTab(
                    state = state,
                    onSelectCategory = viewModel::selectMineCategory,
                    onRetry = viewModel::refreshCurrentTab,
                    onLoadMore = viewModel::loadMoreMine,
                    onOpenActivity = { id, title ->
                        onNavigate(PocketUniNavKey.ActivityDetail(account.id, id, title))
                    },
                )
                PocketUniHomeTab.CREDITS -> PocketUniCreditTab(
                    state = state,
                    onSelectSubTab = viewModel::selectCreditSubTab,
                    onRetry = viewModel::refreshCredits,
                    onLoadMore = viewModel::loadMoreCreditRecords,
                )
                PocketUniHomeTab.GRAB -> PocketUniGrabTab(
                    state = state,
                    onCreateTask = { onNavigate(PocketUniNavKey.GrabConfig(accountId = account.id)) },
                    onStopTask = viewModel::stopGrabTask,
                    onDeleteTask = viewModel::deleteGrabTask,
                    onClearFinished = viewModel::clearFinishedGrabTasks,
                    onInspectEvents = viewModel::inspectTaskEvents,
                )
            }
        }
    }
}

@Composable
private fun AccountSwitchStrip(
    accounts: List<PocketUniAccountEntity>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.extraSmall),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        items(accounts, key = { it.id }) { item ->
            FilterChip(
                selected = item.id == selectedId,
                onClick = { onSelect(item.id) },
                label = { Text("${item.realName} · ${item.schoolName}") },
            )
        }
    }
}
