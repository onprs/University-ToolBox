package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityDetailDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityPrimaryAction
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialFieldDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniRewardBadges
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.formatPocketUniNumber
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.resolvePocketUniCreditUnit
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniActivityDetailUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniActivityDetailViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniDetailTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniUiText
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketUniActivityDetailScreen(
    viewModel: PocketUniActivityDetailViewModel,
    onScheduleGrab: (activityId: Long, activityTitle: String) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showCancelApplyDialog by remember { mutableStateOf(false) }
    var showEvaluateDialog by remember { mutableStateOf(false) }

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
            ActivityDetailTopBar(
                state = state,
                onBack = onBack,
                onToggleCollect = viewModel::toggleCollect,
                onRefresh = viewModel::refresh,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .consumeWindowInsets(innerPadding)
        val loadError = state.loadError
        val detail = state.detail
        when {
            state.isLoading && detail == null -> LoadingStateView(modifier = modifier)
            loadError != null && detail == null -> ErrorStateView(
                title = stringResource(R.string.pocketuni_detail_title),
                message = loadError.asString(),
                onRetry = viewModel::refresh,
                modifier = modifier,
            )
            detail != null -> ActivityDetailBody(
                state = state,
                detail = detail,
                onSelectTab = viewModel::selectTab,
                onLoadMoreTab = viewModel::loadMoreTabData,
                onJoin = viewModel::joinActivity,
                onCancel = viewModel::cancelJoin,
                onCancelApply = { showCancelApplyDialog = true },
                onEvaluate = { showEvaluateDialog = true },
                onScheduleGrab = {
                    val title = state.detail?.baseInfo?.name.orEmpty().ifBlank { state.fallbackTitle }
                    onScheduleGrab(state.activityId, title)
                },
                modifier = modifier,
            )
        }
    }

    ActivityDetailDialogs(
        state = state,
        showCancelApplyDialog = showCancelApplyDialog,
        showEvaluateDialog = showEvaluateDialog,
        onSubmitMaterials = viewModel::submitMaterialsAndJoin,
        onClearMaterialError = viewModel::clearMaterialValidationError,
        onDismissMaterials = viewModel::dismissMaterialsDialog,
        onConfirmCancelApply = { reason ->
            showCancelApplyDialog = false
            viewModel.cancelJoinWithReason(reason)
        },
        onDismissCancelApply = { showCancelApplyDialog = false },
        onConfirmEvaluate = { star, content ->
            showEvaluateDialog = false
            viewModel.submitEvaluate(star, content)
        },
        onDismissEvaluate = { showEvaluateDialog = false },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActivityDetailTopBar(
    state: PocketUniActivityDetailUiState,
    onBack: () -> Unit,
    onToggleCollect: () -> Unit,
    onRefresh: () -> Unit,
) {
    TopAppBar(
        title = {
            val resolved = state.detail?.baseInfo?.name?.ifBlank { state.fallbackTitle }
                ?: state.fallbackTitle.ifBlank { stringResource(R.string.pocketuni_detail_title) }
            Text(text = resolved, maxLines = 1)
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.pocketuni_nav_back),
                )
            }
        },
        actions = {
            state.detail?.let { detail ->
                IconButton(onClick = onToggleCollect, enabled = !state.isSubmittingAction) {
                    val icon = if (detail.isCollected) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder
                    val desc = if (detail.isCollected) {
                        R.string.pocketuni_detail_uncollect
                    } else {
                        R.string.pocketuni_detail_collect
                    }
                    Icon(imageVector = icon, contentDescription = stringResource(desc))
                }
            }
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.pocketuni_nav_refresh),
                )
            }
        },
    )
}

@Composable
private fun ActivityDetailDialogs(
    state: PocketUniActivityDetailUiState,
    showCancelApplyDialog: Boolean,
    showEvaluateDialog: Boolean,
    onSubmitMaterials: (Map<Long, String>) -> Unit,
    onClearMaterialError: () -> Unit,
    onDismissMaterials: () -> Unit,
    onConfirmCancelApply: (String) -> Unit,
    onDismissCancelApply: () -> Unit,
    onConfirmEvaluate: (Double, String) -> Unit,
    onDismissEvaluate: () -> Unit,
) {
    state.pendingMaterialFields?.let { fields ->
        JoinMaterialsDialog(
            fields = fields,
            isSubmitting = state.isSubmittingAction,
            validationError = state.materialValidationError,
            onInputChanged = onClearMaterialError,
            onSubmit = onSubmitMaterials,
            onDismiss = onDismissMaterials,
        )
    }
    if (showCancelApplyDialog) {
        CancelApplyDialog(onConfirm = onConfirmCancelApply, onDismiss = onDismissCancelApply)
    }
    if (showEvaluateDialog) {
        EvaluateActivityDialog(onConfirm = onConfirmEvaluate, onDismiss = onDismissEvaluate)
    }
}

@Composable
private fun ActivityDetailBody(
    state: PocketUniActivityDetailUiState,
    detail: PuActivityDetailDto,
    onSelectTab: (PocketUniDetailTab) -> Unit,
    onLoadMoreTab: () -> Unit,
    onJoin: () -> Unit,
    onCancel: () -> Unit,
    onCancelApply: () -> Unit,
    onEvaluate: () -> Unit,
    onScheduleGrab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = listOf(
        PocketUniDetailTab.OVERVIEW to R.string.pocketuni_detail_tab_overview,
        PocketUniDetailTab.NEWS to R.string.pocketuni_detail_tab_news,
        PocketUniDetailTab.MEMBERS to R.string.pocketuni_detail_tab_members,
        PocketUniDetailTab.EVALUATES to R.string.pocketuni_detail_tab_evaluates,
    )

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
    ) {
        item(key = "summary") {
            ActivityHeaderCard(
                detail = detail,
                activityId = state.activityId,
                subCategoryName = state.subCategoryName,
                categoryOrder = state.categoryOrder,
                creditUnit = state.creditUnit,
            )
        }
        item(key = "actions") {
            ActivityActionRow(
                detail = detail,
                isSubmitting = state.isSubmittingAction,
                onJoin = onJoin,
                onCancel = onCancel,
                onCancelApply = onCancelApply,
                onEvaluate = onEvaluate,
                onScheduleGrab = onScheduleGrab,
            )
        }
        item(key = "tabs") {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                tabs.forEach { (tab, labelRes) ->
                    FilterChip(
                        selected = state.selectedTab == tab,
                        onClick = { onSelectTab(tab) },
                        label = { Text(stringResource(labelRes)) },
                    )
                }
            }
        }
        when (state.selectedTab) {
            PocketUniDetailTab.OVERVIEW -> item(key = "overview") {
                ActivityOverviewCard(
                    detail = detail,
                    subCategoryName = state.subCategoryName,
                    creditUnit = state.creditUnit,
                )
            }
            PocketUniDetailTab.NEWS -> activityNoticeItems(state, onLoadMoreTab)
            PocketUniDetailTab.MEMBERS -> activityMemberItems(state, onLoadMoreTab)
            PocketUniDetailTab.EVALUATES -> activityEvaluateItems(state, onEvaluate, onLoadMoreTab)
        }
    }
}

private fun LazyListScope.activityNoticeItems(state: PocketUniActivityDetailUiState, onLoadMore: () -> Unit) {
    if (state.isLoadingTabData && state.notices.isEmpty()) {
        item(key = "loading_news") { LoadingStateView() }
        return
    }
    if (state.notices.isEmpty()) {
        item(key = "empty_news") {
            EmptyStateView(title = stringResource(R.string.pocketuni_detail_empty_news))
        }
        return
    }
    itemsIndexed(state.notices, key = { idx, item -> "notice_${idx}_${item.id}" }) { _, notice ->
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(ToolboxSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                Text(notice.title, style = MaterialTheme.typography.titleSmall)
                if (notice.content.isNotBlank()) {
                    Text(notice.content, style = MaterialTheme.typography.bodyMedium)
                }
                if (notice.createdAt.isNotBlank()) {
                    Text(
                        notice.createdAt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    if (state.hasMoreNotices) {
        item(key = "load_more_news") {
            FilledTonalButton(
                onClick = onLoadMore,
                enabled = !state.isLoadingTabData,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pocketuni_load_more))
            }
        }
    }
}

private fun LazyListScope.activityMemberItems(state: PocketUniActivityDetailUiState, onLoadMore: () -> Unit) {
    if (state.isLoadingTabData && state.members.isEmpty()) {
        item(key = "loading_members") { LoadingStateView() }
        return
    }
    if (state.members.isEmpty()) {
        item(key = "empty_members") {
            EmptyStateView(title = stringResource(R.string.pocketuni_detail_empty_members))
        }
        return
    }
    itemsIndexed(state.members, key = { idx, m -> "member_${idx}_${m.id}_${m.uid}" }) { _, member ->
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(ToolboxSpacing.medium),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(member.realname, style = MaterialTheme.typography.titleSmall)
                    val orgText = listOf(member.college, member.major)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    Text(
                        text = orgText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (member.signName.isNotBlank()) {
                    ToolboxStatusBadge(
                        text = member.signName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
    if (state.hasMoreMembers) {
        item(key = "load_more_members") {
            FilledTonalButton(
                onClick = onLoadMore,
                enabled = !state.isLoadingTabData,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pocketuni_load_more))
            }
        }
    }
}

private fun LazyListScope.activityEvaluateItems(
    state: PocketUniActivityDetailUiState,
    onEvaluate: () -> Unit,
    onLoadMore: () -> Unit,
) {
    item(key = "eval_btn") {
        OutlinedButton(onClick = onEvaluate, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.pocketuni_detail_evaluate_action))
        }
    }
    if (state.isLoadingTabData && state.evaluates.isEmpty()) {
        item(key = "loading_evals") { LoadingStateView() }
        return
    }
    if (state.evaluates.isEmpty()) {
        item(key = "empty_evals") {
            EmptyStateView(title = stringResource(R.string.pocketuni_detail_empty_evaluates))
        }
        return
    }
    itemsIndexed(state.evaluates, key = { idx, item -> "eval_${idx}_${item.id}" }) { _, item ->
        ElevatedCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(ToolboxSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(item.realname, style = MaterialTheme.typography.titleSmall)
                    Text(
                        String.format(Locale.US, "%.1f ★", item.star),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (item.content.isNotBlank()) {
                    Text(item.content, style = MaterialTheme.typography.bodyMedium)
                }
                if (item.createdAt.isNotBlank()) {
                    Text(
                        item.createdAt,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    if (state.hasMoreEvaluates) {
        item(key = "load_more_evals") {
            FilledTonalButton(
                onClick = onLoadMore,
                enabled = !state.isLoadingTabData,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pocketuni_load_more))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityHeaderCard(
    detail: PuActivityDetailDto,
    activityId: Long,
    subCategoryName: String,
    categoryOrder: List<String>,
    creditUnit: String,
) {
    val base = detail.baseInfo
    val categoryLabel = listOf(base.categoryName.trim(), subCategoryName.trim())
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" · ")
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Text(base.name.ifBlank { "#$activityId" }, style = MaterialTheme.typography.titleMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                PocketUniRewardBadges(
                    credit = base.credit,
                    puAmount = base.puAmount,
                    creditUnit = creditUnit,
                    categoryLabel = categoryLabel,
                    categoryOrder = categoryOrder,
                )
                if (base.statusName.isNotBlank()) {
                    ToolboxStatusBadge(
                        text = base.statusName,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (base.levelName.isNotBlank()) {
                    ToolboxStatusBadge(
                        text = base.levelName,
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val quotaText = if (base.allowUserCount > 0) {
                    stringResource(R.string.pocketuni_quota_badge, base.joinUserCount, base.allowUserCount)
                } else {
                    stringResource(R.string.pocketuni_quota_unlimited, base.joinUserCount)
                }
                ToolboxStatusBadge(
                    text = quotaText,
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (detail.creditTipContent.isNotBlank()) {
                Text(
                    text = detail.creditTipContent,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun ActivityActionRow(
    detail: PuActivityDetailDto,
    isSubmitting: Boolean,
    onJoin: () -> Unit,
    onCancel: () -> Unit,
    onCancelApply: () -> Unit,
    onEvaluate: () -> Unit,
    onScheduleGrab: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        when (detail.resolvedPrimaryAction) {
            PuActivityPrimaryAction.EVALUATE -> {
                Button(
                    onClick = onEvaluate,
                    enabled = !isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pocketuni_detail_evaluate_action))
                }
            }
            PuActivityPrimaryAction.CANCEL_APPLY -> {
                OutlinedButton(
                    onClick = onCancelApply,
                    enabled = !isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pocketuni_detail_cancel_apply))
                }
            }
            PuActivityPrimaryAction.CANCEL -> {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.pocketuni_detail_cancel))
                }
            }
            PuActivityPrimaryAction.JOIN -> {
                Button(
                    onClick = onJoin,
                    enabled = !isSubmitting,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(detail.primaryActionLabel.ifBlank { stringResource(R.string.pocketuni_detail_join) })
                }
            }
            PuActivityPrimaryAction.UNAVAILABLE -> {
                OutlinedButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.weight(1f),
                ) {
                    val label = detail.primaryActionLabel
                        .ifBlank { detail.baseInfo.statusName }
                        .ifBlank { stringResource(R.string.pocketuni_detail_action_unavailable) }
                    Text(label)
                }
            }
        }
        if (detail.canScheduleGrab) {
            FilledTonalButton(onClick = onScheduleGrab) {
                Icon(Icons.Outlined.Bolt, contentDescription = null)
                Text(
                    text = stringResource(R.string.pocketuni_detail_schedule_grab),
                    modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
                )
            }
        }
    }
}

@Composable
private fun ActivityOverviewCard(detail: PuActivityDetailDto, subCategoryName: String, creditUnit: String) {
    val base = detail.baseInfo
    val unit = resolvePocketUniCreditUnit(creditUnit)
    val creditText = if (base.credit > 0.0) {
        stringResource(R.string.pocketuni_credit_amount_with_unit, formatPocketUniNumber(base.credit), unit)
    } else {
        stringResource(R.string.pocketuni_credit_none_badge)
    }
    val rewardSummary = buildList {
        add(creditText)
        if (base.puAmount > 0.0) {
            add(stringResource(R.string.pocketuni_pu_bean_badge, formatPocketUniNumber(base.puAmount)))
        }
    }.joinToString(" · ")
    val categorySummary = listOf(base.categoryName.trim(), subCategoryName.trim())
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" / ")
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_credit_category),
                value = categorySummary,
            )
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_reward),
                value = rewardSummary,
            )
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_level),
                value = base.levelName,
            )
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_join_time),
                value = listOf(base.joinStartTime, base.joinEndTime).filter { it.isNotBlank() }.joinToString(" ~ "),
            )
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_event_time),
                value = listOf(base.startTime, base.endTime).filter { it.isNotBlank() }.joinToString(" ~ "),
            )
            DetailMetaRow(label = stringResource(R.string.pocketuni_detail_address), value = base.address)
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_organizer),
                value = listOfNotNull(base.tribeName.takeIf { it.isNotBlank() }, detail.college?.name, detail.org?.name)
                    .joinToString(" · "),
            )
            DetailMetaRow(
                label = stringResource(R.string.pocketuni_detail_contact),
                value = listOf(base.contact, base.contactPhone).filter { it.isNotBlank() }.joinToString(" "),
            )
            if (base.description.isNotBlank()) {
                Text(
                    text = stringResource(R.string.pocketuni_detail_description),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = base.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DetailMetaRow(label: String, value: String) {
    if (value.isBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun JoinMaterialsDialog(
    fields: List<PuJoinMaterialFieldDto>,
    isSubmitting: Boolean,
    validationError: PocketUniUiText?,
    onInputChanged: () -> Unit,
    onSubmit: (Map<Long, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val inputs = remember(fields) { mutableStateMapOf<Long, String>() }
    val requiredTag = stringResource(R.string.pocketuni_detail_material_required)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pocketuni_detail_materials_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            ) {
                fields.forEach { field ->
                    val label = if (field.isRequired) "${field.title} ($requiredTag)" else field.title
                    OutlinedTextField(
                        value = inputs[field.id].orEmpty(),
                        onValueChange = {
                            inputs[field.id] = it
                            onInputChanged()
                        },
                        label = { Text(label) },
                        placeholder = {
                            Text(
                                if (field.isAttachmentType) {
                                    stringResource(R.string.pocketuni_detail_material_attachment_hint)
                                } else {
                                    field.desc
                                },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                validationError?.let { err ->
                    Text(
                        text = err.asString(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pocketuni_common_cancel)) }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(inputs.toMap()) },
                enabled = !isSubmitting,
            ) {
                Text(stringResource(R.string.pocketuni_detail_materials_submit))
            }
        },
    )
}

@Composable
private fun CancelApplyDialog(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pocketuni_detail_cancel_reason_title)) },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                placeholder = { Text(stringResource(R.string.pocketuni_detail_cancel_reason_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pocketuni_common_cancel)) }
        },
        confirmButton = {
            Button(onClick = { onConfirm(reason) }) { Text(stringResource(R.string.pocketuni_common_confirm)) }
        },
    )
}

@Composable
private fun EvaluateActivityDialog(onConfirm: (Double, String) -> Unit, onDismiss: () -> Unit) {
    var star by remember { mutableFloatStateOf(DEFAULT_EVALUATE_STAR) }
    var content by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pocketuni_detail_evaluate_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                Text(stringResource(R.string.pocketuni_detail_evaluate_star, star))
                Slider(
                    value = star,
                    onValueChange = { star = it },
                    valueRange = 1f..5f,
                    steps = 3,
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    placeholder = { Text(stringResource(R.string.pocketuni_detail_evaluate_content_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.pocketuni_common_cancel)) }
        },
        confirmButton = {
            Button(onClick = { onConfirm(star.toDouble(), content) }) {
                Text(stringResource(R.string.pocketuni_common_confirm))
            }
        },
    )
}

private const val DEFAULT_EVALUATE_STAR = 5f
