package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen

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
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SchoolRunNavKey
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.backendPresetLabel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.LedgerOperation
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeTab
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeUiState
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchoolRunHomeScreen(viewModel: SchoolRunHomeViewModel, onNavigate: (SchoolRunNavKey) -> Unit, onBack: () -> Unit) {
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
            SchoolRunHomeTopBar(
                state = state,
                onBack = onBack,
                onRefresh = viewModel::refreshCurrentTab,
                onOpenAccounts = { onNavigate(SchoolRunNavKey.Accounts) },
            )
        },
        bottomBar = {
            if (state.isAllowed && state.selectedAccount != null) {
                SchoolRunHomeBottomBar(
                    selectedTab = state.selectedTab,
                    onSelectTab = viewModel::selectTab,
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        SchoolRunHomeContent(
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
private fun SchoolRunHomeTopBar(
    state: SchoolRunHomeUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenAccounts: () -> Unit,
) {
    TopAppBar(
        title = { Text(text = stringResource(R.string.schoolrun_tool_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.schoolrun_nav_back),
                )
            }
        },
        actions = {
            if (state.isAllowed && state.selectedAccount != null) {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.schoolrun_nav_refresh),
                    )
                }
            }
            IconButton(onClick = onOpenAccounts) {
                Icon(
                    imageVector = Icons.Outlined.ManageAccounts,
                    contentDescription = stringResource(R.string.schoolrun_nav_accounts),
                )
            }
        },
    )
}

@Composable
private fun SchoolRunHomeBottomBar(selectedTab: SchoolRunHomeTab, onSelectTab: (SchoolRunHomeTab) -> Unit) {
    NavigationBar {
        NavigationBarItem(
            selected = selectedTab == SchoolRunHomeTab.SIMULATE,
            onClick = { onSelectTab(SchoolRunHomeTab.SIMULATE) },
            icon = { Icon(Icons.AutoMirrored.Outlined.DirectionsRun, contentDescription = null) },
            label = { Text(stringResource(R.string.schoolrun_tab_simulate)) },
        )
        NavigationBarItem(
            selected = selectedTab == SchoolRunHomeTab.RECORDS,
            onClick = { onSelectTab(SchoolRunHomeTab.RECORDS) },
            icon = { Icon(Icons.AutoMirrored.Outlined.ListAlt, contentDescription = null) },
            label = { Text(stringResource(R.string.schoolrun_tab_records)) },
        )
        NavigationBarItem(
            selected = selectedTab == SchoolRunHomeTab.LEDGER,
            onClick = { onSelectTab(SchoolRunHomeTab.LEDGER) },
            icon = { Icon(Icons.Outlined.History, contentDescription = null) },
            label = { Text(stringResource(R.string.schoolrun_tab_ledger)) },
        )
    }
}

@Composable
private fun SchoolRunHomeContent(
    state: SchoolRunHomeUiState,
    viewModel: SchoolRunHomeViewModel,
    onNavigate: (SchoolRunNavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!state.isAllowed) {
        Box(modifier = modifier.padding(ToolboxSpacing.medium)) {
            LockedToolCard(
                toolTitle = stringResource(R.string.schoolrun_tool_title),
                toolDescription = stringResource(R.string.schoolrun_tool_description),
                requiredTier = LicenseTier.STANDARD,
            )
        }
        return
    }
    val account = state.selectedAccount
    if (account == null) {
        EmptyStateView(
            title = stringResource(R.string.schoolrun_no_account_title),
            description = stringResource(R.string.schoolrun_no_account_desc),
            icon = Icons.Outlined.AccountCircle,
            actionLabel = stringResource(R.string.schoolrun_action_add_account),
            onAction = { onNavigate(SchoolRunNavKey.Accounts) },
            modifier = modifier,
        )
        return
    }

    Column(modifier = modifier) {
        if (state.accounts.size > 1) {
            SchoolRunAccountStrip(
                accounts = state.accounts,
                selectedId = account.id,
                onSelect = viewModel::selectAccount,
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (state.selectedTab) {
                SchoolRunHomeTab.SIMULATE -> SchoolRunSimulateTab(
                    state = state,
                    onRefresh = viewModel::refreshCurrentTab,
                    onSwapCheckpoints = viewModel::swapCheckpoints,
                    onRegeneratePreview = viewModel::regeneratePreviewTrack,
                    onUpdateForm = viewModel::updateSimulationForm,
                    onStartUpload = viewModel::startSimulationUpload,
                    onStopUpload = viewModel::cancelSimulationUpload,
                    onRollbackBatch = { batchId -> viewModel.rollbackBatch(batchId = batchId) },
                )

                SchoolRunHomeTab.RECORDS -> SchoolRunRecordsTab(
                    state = state,
                    nowEpochMs = viewModel.currentTimeMillis(),
                    onRefresh = viewModel::refreshCurrentTab,
                    onSelectFilter = viewModel::selectRecordFilter,
                    onOpenDetail = { recordId ->
                        onNavigate(SchoolRunNavKey.RecordDetail(account.id, recordId))
                    },
                    onDeleteSingle = viewModel::deleteSingleRecord,
                    onUpdateBatchDelete = viewModel::updateBatchDeleteDraft,
                    onPreviewBatchDelete = viewModel::previewBatchDelete,
                    onConfirmBatchDelete = viewModel::confirmBatchDelete,
                )

                SchoolRunHomeTab.LEDGER -> SchoolRunLedgerTab(
                    state = state,
                    onRollbackLatest = { viewModel.rollbackBatch(batchId = null, rollbackAll = false) },
                    onRollbackAll = { viewModel.rollbackBatch(batchId = null, rollbackAll = true) },
                    onRollbackSingle = { batchId -> viewModel.rollbackBatch(batchId = batchId) },
                    onAudit = { viewModel.runLedgerOperation(LedgerOperation.AUDIT) },
                    onPrune = { viewModel.runLedgerOperation(LedgerOperation.PRUNE) },
                    onAdopt = { viewModel.runLedgerOperation(LedgerOperation.ADOPT) },
                    onForget = { viewModel.runLedgerOperation(LedgerOperation.FORGET) },
                )
            }
        }
    }
}

@Composable
private fun SchoolRunAccountStrip(
    accounts: List<SchoolRunAccountEntity>,
    selectedId: String,
    onSelect: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.extraSmall),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        items(accounts, key = { it.id }) { item ->
            val routeLabel = backendPresetLabel(item.backendPreset)
            FilterChip(
                selected = item.id == selectedId,
                onClick = { onSelect(item.id) },
                label = { Text("${item.displayName} · ${item.schoolName} ($routeLabel)") },
            )
        }
    }
}
