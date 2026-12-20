package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.LedgerAuditReport
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.LedgerBatchItem
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeUiState

private sealed interface LedgerConfirmAction {
    data class RollbackOne(val batch: LedgerBatchItem) : LedgerConfirmAction

    data class RollbackLatest(val count: Int) : LedgerConfirmAction

    data class RollbackAll(val count: Int) : LedgerConfirmAction

    data object ForgetAll : LedgerConfirmAction
}

@Suppress("LongParameterList")
@Composable
fun SchoolRunLedgerTab(
    state: SchoolRunHomeUiState,
    onRollbackLatest: () -> Unit,
    onRollbackAll: () -> Unit,
    onRollbackSingle: (String) -> Unit,
    onAudit: () -> Unit,
    onPrune: () -> Unit,
    onAdopt: () -> Unit,
    onForget: () -> Unit,
) {
    var confirmAction by remember { mutableStateOf<LedgerConfirmAction?>(null) }
    val batches = state.ledgerBatches
    val totalTracked = batches.sumOf { it.recordIds.size }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
    ) {
        item(key = "ledger_tools") {
            LedgerToolsCard(
                batchCount = batches.size,
                totalTracked = totalTracked,
                isBusy = state.isLedgerBusy,
                onRollbackLatest = {
                    val latestCount = batches.firstOrNull()?.recordIds?.size ?: 0
                    if (latestCount > 0) confirmAction = LedgerConfirmAction.RollbackLatest(latestCount)
                },
                onRollbackAll = {
                    if (totalTracked > 0) confirmAction = LedgerConfirmAction.RollbackAll(totalTracked)
                },
                onAudit = onAudit,
                onPrune = onPrune,
                onAdopt = onAdopt,
                onForget = {
                    if (batches.isNotEmpty()) confirmAction = LedgerConfirmAction.ForgetAll
                },
            )
        }

        state.auditReport?.let { report ->
            item(key = "audit_report") {
                LedgerAuditReportCard(report = report)
            }
        }

        if (batches.isEmpty()) {
            item(key = "ledger_empty") {
                EmptyStateView(
                    title = stringResource(R.string.schoolrun_ledger_empty_title),
                    description = stringResource(R.string.schoolrun_ledger_empty_desc),
                )
            }
        } else {
            items(batches, key = { it.batchId }) { batch ->
                LedgerBatchCard(
                    batch = batch,
                    isBusy = state.isLedgerBusy,
                    onRollback = { confirmAction = LedgerConfirmAction.RollbackOne(batch) },
                )
            }
        }
    }

    confirmAction?.let { action ->
        LedgerConfirmDialog(
            action = action,
            onDismiss = { confirmAction = null },
            onConfirm = {
                when (action) {
                    is LedgerConfirmAction.RollbackOne -> onRollbackSingle(action.batch.batchId)
                    is LedgerConfirmAction.RollbackLatest -> onRollbackLatest()
                    is LedgerConfirmAction.RollbackAll -> onRollbackAll()
                    LedgerConfirmAction.ForgetAll -> onForget()
                }
                confirmAction = null
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LedgerToolsCard(
    batchCount: Int,
    totalTracked: Int,
    isBusy: Boolean,
    onRollbackLatest: () -> Unit,
    onRollbackAll: () -> Unit,
    onAudit: () -> Unit,
    onPrune: () -> Unit,
    onAdopt: () -> Unit,
    onForget: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(
                title = stringResource(R.string.schoolrun_ledger_tools_title),
                subtitle = stringResource(R.string.schoolrun_ledger_summary_fmt, batchCount, totalTracked),
            )
            if (isBusy) {
                ToolboxLinearProgressBar()
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            ) {
                FilledTonalButton(
                    onClick = onRollbackLatest,
                    enabled = !isBusy && batchCount > 0,
                ) {
                    Text(stringResource(R.string.schoolrun_ledger_rollback_last))
                }
                OutlinedButton(
                    onClick = onRollbackAll,
                    enabled = !isBusy && batchCount > 0,
                ) {
                    Text(stringResource(R.string.schoolrun_ledger_rollback_all))
                }
                OutlinedButton(onClick = onAudit, enabled = !isBusy) {
                    Text(stringResource(R.string.schoolrun_ledger_audit))
                }
                OutlinedButton(onClick = onPrune, enabled = !isBusy && batchCount > 0) {
                    Text(stringResource(R.string.schoolrun_ledger_prune))
                }
                OutlinedButton(onClick = onAdopt, enabled = !isBusy) {
                    Text(stringResource(R.string.schoolrun_ledger_adopt))
                }
                OutlinedButton(onClick = onForget, enabled = !isBusy && batchCount > 0) {
                    Text(stringResource(R.string.schoolrun_ledger_forget))
                }
            }
        }
    }
}

@Composable
private fun LedgerAuditReportCard(report: LedgerAuditReport) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            ToolboxSectionHeader(title = stringResource(R.string.schoolrun_ledger_audit_title))
            Text(
                text = stringResource(
                    R.string.schoolrun_ledger_audit_server,
                    report.serverTotalRuns,
                    report.serverValidRuns,
                    report.coveredDatesCount,
                    report.duplicateDatesCount,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(
                    R.string.schoolrun_ledger_audit_local,
                    report.ledgerUniqueEntries,
                    report.orphanIds.size,
                    report.unregisteredServerIds.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (report.orphanIds.isEmpty() && report.unregisteredServerIds.isEmpty()) {
                Text(
                    text = stringResource(R.string.schoolrun_ledger_audit_consistent),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (report.serverRecordsTruncatedWarning) {
                Text(
                    text = stringResource(
                        R.string.schoolrun_records_truncated_warning,
                        report.serverTotalRuns,
                        report.serverListedCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun LedgerBatchCard(batch: LedgerBatchItem, isBusy: Boolean, onRollback: () -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = formatEpochDateTime(batch.createdAtEpochMs),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(
                            R.string.schoolrun_ledger_batch_meta,
                            batch.recordIds.size,
                            batch.validCount,
                            batch.invalidCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ToolboxStatusBadge(
                    text = if (batch.source == SchoolRunRepository.LEDGER_SOURCE_FINGERPRINT) {
                        stringResource(R.string.schoolrun_ledger_source_adopted)
                    } else {
                        stringResource(R.string.schoolrun_ledger_source_upload)
                    },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (batch.validRunsBefore != null && batch.validRunsAfter != null) {
                Text(
                    text = stringResource(
                        R.string.schoolrun_upload_result_stats_delta,
                        batch.validRunsBefore,
                        batch.validRunsAfter,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(onClick = onRollback, enabled = !isBusy) {
                    Text(stringResource(R.string.schoolrun_ledger_batch_rollback))
                }
            }
        }
    }
}

@Composable
private fun LedgerConfirmDialog(action: LedgerConfirmAction, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val isForget = action is LedgerConfirmAction.ForgetAll
    val titleRes = if (isForget) {
        R.string.schoolrun_ledger_forget_confirm_title
    } else {
        R.string.schoolrun_ledger_rollback_confirm_title
    }
    val message = when (action) {
        is LedgerConfirmAction.RollbackOne -> stringResource(
            R.string.schoolrun_ledger_rollback_confirm_msg,
            action.batch.recordIds.size,
        )

        is LedgerConfirmAction.RollbackLatest -> stringResource(
            R.string.schoolrun_ledger_rollback_confirm_msg,
            action.count,
        )

        is LedgerConfirmAction.RollbackAll -> stringResource(
            R.string.schoolrun_ledger_rollback_confirm_msg,
            action.count,
        )

        LedgerConfirmAction.ForgetAll -> stringResource(R.string.schoolrun_ledger_forget_confirm_msg)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(titleRes)) },
        text = { Text(message) },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.schoolrun_common_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.schoolrun_common_confirm))
            }
        },
    )
}
