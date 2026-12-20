package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordDeleteScope
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordSortOrder
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochShortDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDistance
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDurationMillis
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunPace
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.BatchDeleteDraft
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.RecordListFilter
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeUiState

@Suppress("LongParameterList")
@Composable
fun SchoolRunRecordsTab(
    state: SchoolRunHomeUiState,
    nowEpochMs: Long,
    onRefresh: () -> Unit,
    onSelectFilter: (RecordListFilter) -> Unit,
    onOpenDetail: (String) -> Unit,
    onDeleteSingle: (String) -> Unit,
    onUpdateBatchDelete: ((BatchDeleteDraft) -> BatchDeleteDraft) -> Unit,
    onPreviewBatchDelete: () -> Unit,
    onConfirmBatchDelete: () -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<SunshineRunRecordDto?>(null) }
    var showBatchDeleteDialog by remember { mutableStateOf(false) }

    when {
        state.isRecordsLoading && state.serverRecords.isEmpty() -> {
            LoadingStateView(message = stringResource(R.string.schoolrun_common_loading))
            return
        }

        state.recordsError != null && state.serverRecords.isEmpty() -> {
            ErrorStateView(
                title = stringResource(R.string.schoolrun_tab_records),
                message = state.recordsError,
                retryLabel = stringResource(R.string.schoolrun_common_retry),
                onRetry = onRefresh,
            )
            return
        }
    }

    val filtered = state.filteredServerRecords(nowEpochMs)
    val managedIds = state.managedRecordIds

    Column(modifier = Modifier.fillMaxSize()) {
        RecordsHeaderStrip(
            state = state,
            onOpenBatchDelete = { showBatchDeleteDialog = true },
        )
        RecordsFilterStrip(
            selected = state.recordFilter,
            onSelect = onSelectFilter,
        )
        if (filtered.isEmpty()) {
            EmptyStateView(
                title = stringResource(R.string.schoolrun_records_empty_title),
                description = stringResource(R.string.schoolrun_records_empty_desc),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(ToolboxSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            ) {
                items(filtered, key = { it.id }) { record ->
                    ServerRecordCard(
                        record = record,
                        isManaged = record.id in managedIds,
                        onOpen = { onOpenDetail(record.id) },
                        onDelete = { pendingDelete = record },
                    )
                }
            }
        }
    }

    pendingDelete?.let { target ->
        SingleRecordDeleteDialog(
            target = target,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                onDeleteSingle(target.id)
                pendingDelete = null
            },
        )
    }

    if (showBatchDeleteDialog) {
        ConditionalBatchDeleteDialog(
            draft = state.batchDeleteDraft,
            onUpdateDraft = onUpdateBatchDelete,
            onPreview = onPreviewBatchDelete,
            onConfirmDelete = {
                onConfirmBatchDelete()
                showBatchDeleteDialog = false
            },
            onDismiss = { showBatchDeleteDialog = false },
        )
    }
}

@Composable
private fun SingleRecordDeleteDialog(target: SunshineRunRecordDto, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schoolrun_record_delete_title)) },
        text = {
            Text(
                stringResource(
                    R.string.schoolrun_record_delete_msg,
                    formatEpochDateTime(target.startTime),
                    formatRunDistance(target.totalDistance),
                ),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schoolrun_common_cancel)) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.schoolrun_common_delete)) }
        },
    )
}

@Composable
private fun RecordsHeaderStrip(state: SchoolRunHomeUiState, onOpenBatchDelete: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.small),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.schoolrun_records_summary,
                    state.serverRecords.size,
                    state.serverRecords.count { it.valid },
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            FilledTonalButton(
                onClick = onOpenBatchDelete,
                enabled = state.serverRecords.isNotEmpty(),
            ) {
                Icon(Icons.Outlined.DeleteSweep, contentDescription = null)
                Text(
                    text = stringResource(R.string.schoolrun_records_batch_delete),
                    modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
                )
            }
        }
        if (state.recordsCountMismatch) {
            Text(
                text = stringResource(
                    R.string.schoolrun_records_truncated_warning,
                    state.serverTotalRunsFromStats,
                    state.serverRecords.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun RecordsFilterStrip(selected: RecordListFilter, onSelect: (RecordListFilter) -> Unit) {
    val entries = listOf(
        RecordListFilter.ALL to R.string.schoolrun_records_filter_all,
        RecordListFilter.VALID to R.string.schoolrun_records_filter_valid,
        RecordListFilter.INVALID to R.string.schoolrun_records_filter_invalid,
        RecordListFilter.PAST to R.string.schoolrun_records_filter_past,
        RecordListFilter.FUTURE to R.string.schoolrun_records_filter_future,
        RecordListFilter.MANAGED to R.string.schoolrun_records_filter_managed,
    )
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = ToolboxSpacing.medium),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        items(entries, key = { it.first.name }) { (filter, labelRes) ->
            FilterChip(
                selected = selected == filter,
                onClick = { onSelect(filter) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerRecordCard(
    record: SunshineRunRecordDto,
    isManaged: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                Text(
                    text = formatEpochDateTime(record.startTime),
                    style = MaterialTheme.typography.titleSmall,
                )
                ServerRecordBadges(record = record, isManaged = isManaged)
                val createdPart = record.createdAt?.takeIf { it > 0L }?.let {
                    " · " + stringResource(R.string.schoolrun_record_created_at_fmt, formatEpochShortDateTime(it))
                }.orEmpty()
                Text(
                    text = "${formatRunDistance(record.totalDistance)} · " +
                        "${formatRunPace(record.avgPace)}/km · " +
                        "${formatRunDurationMillis(record.totalDuration)}$createdPart",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!record.invalidReason.isNullOrBlank()) {
                    Text(
                        text = record.invalidReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.schoolrun_common_delete),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerRecordBadges(record: SunshineRunRecordDto, isManaged: Boolean) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        ToolboxStatusBadge(
            text = if (record.valid) {
                stringResource(R.string.schoolrun_record_valid_badge)
            } else {
                stringResource(R.string.schoolrun_record_invalid_badge)
            },
            containerColor = if (record.valid) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            },
            contentColor = if (record.valid) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            },
        )
        if (isManaged) {
            ToolboxStatusBadge(
                text = stringResource(R.string.schoolrun_record_managed_badge),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        ToolboxStatusBadge(
            text = stringResource(
                R.string.schoolrun_record_checkpoints_fmt,
                record.checkPointsCount,
                record.totalCheckPoints,
            ),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConditionalBatchDeleteDialog(
    draft: BatchDeleteDraft,
    onUpdateDraft: ((BatchDeleteDraft) -> BatchDeleteDraft) -> Unit,
    onPreview: () -> Unit,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schoolrun_batch_del_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                    ScopeChip(draft, RecordDeleteScope.PAST, R.string.schoolrun_batch_del_scope_past, onUpdateDraft)
                    ScopeChip(draft, RecordDeleteScope.FUTURE, R.string.schoolrun_batch_del_scope_future, onUpdateDraft)
                    ScopeChip(draft, RecordDeleteScope.ALL, R.string.schoolrun_batch_del_scope_all, onUpdateDraft)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                    OrderChip(draft, RecordSortOrder.NEWEST, R.string.schoolrun_batch_del_order_newest, onUpdateDraft)
                    OrderChip(draft, RecordSortOrder.OLDEST, R.string.schoolrun_batch_del_order_oldest, onUpdateDraft)
                }
                OutlinedTextField(
                    value = draft.countInput,
                    onValueChange = { v -> onUpdateDraft { it.copy(countInput = v) } },
                    label = { Text(stringResource(R.string.schoolrun_batch_del_count)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.fromDateInput,
                    onValueChange = { v -> onUpdateDraft { it.copy(fromDateInput = v) } },
                    label = { Text(stringResource(R.string.schoolrun_batch_del_from_date)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = draft.toDateInput,
                    onValueChange = { v -> onUpdateDraft { it.copy(toDateInput = v) } },
                    label = { Text(stringResource(R.string.schoolrun_batch_del_to_date)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                BatchDeletePreviewList(matches = draft.previewMatches)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.schoolrun_common_cancel))
            }
        },
        confirmButton = {
            val matches = draft.previewMatches
            if (matches == null) {
                TextButton(onClick = onPreview) {
                    Text(stringResource(R.string.schoolrun_batch_del_preview_btn))
                }
            } else if (matches.isEmpty()) {
                TextButton(onClick = onPreview) {
                    Text(stringResource(R.string.schoolrun_batch_del_preview_btn))
                }
            } else {
                TextButton(onClick = onConfirmDelete) {
                    Text(stringResource(R.string.schoolrun_batch_del_confirm_btn, matches.size))
                }
            }
        },
    )
}

@Composable
private fun BatchDeletePreviewList(matches: List<SunshineRunRecordDto>?) {
    if (matches == null) return
    if (matches.isEmpty()) {
        Text(
            text = stringResource(R.string.schoolrun_batch_del_no_match),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Text(
        text = stringResource(R.string.schoolrun_batch_del_preview_title, matches.size),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.error,
    )
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 160.dp),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        items(matches, key = { it.id }) { rec ->
            Text(
                text = "${formatEpochDateTime(rec.startTime)} · ${formatRunDistance(rec.totalDistance)} · " +
                    formatRunPace(rec.avgPace),
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider()
        }
    }
}

@Composable
private fun ScopeChip(
    draft: BatchDeleteDraft,
    scope: RecordDeleteScope,
    labelRes: Int,
    onUpdateDraft: ((BatchDeleteDraft) -> BatchDeleteDraft) -> Unit,
) {
    FilterChip(
        selected = draft.scope == scope,
        onClick = { onUpdateDraft { it.copy(scope = scope) } },
        label = { Text(stringResource(labelRes)) },
    )
}

@Composable
private fun OrderChip(
    draft: BatchDeleteDraft,
    order: RecordSortOrder,
    labelRes: Int,
    onUpdateDraft: ((BatchDeleteDraft) -> BatchDeleteDraft) -> Unit,
) {
    FilterChip(
        selected = draft.order == order,
        onClick = { onUpdateDraft { it.copy(order = order) } },
        label = { Text(stringResource(labelRes)) },
    )
}
