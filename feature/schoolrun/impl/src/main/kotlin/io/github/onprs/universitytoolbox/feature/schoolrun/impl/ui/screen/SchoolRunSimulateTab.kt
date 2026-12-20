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
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.BatchUploadReport
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunDashboardSnapshot
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulatedTrack
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationDirection
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.UploadDayResult
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.UploadProgressSnapshot
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.SchoolRunMetricTile
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.TrackPreviewCanvas
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochShortDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDistance
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDurationMillis
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDurationSeconds
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunPace
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeUiState
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SimulationFormState
import kotlin.math.roundToLong

@Composable
fun SchoolRunSimulateTab(
    state: SchoolRunHomeUiState,
    onRefresh: () -> Unit,
    onSwapCheckpoints: () -> Unit,
    onRegeneratePreview: () -> Unit,
    onUpdateForm: ((SimulationFormState) -> SimulationFormState) -> Unit,
    onStartUpload: () -> Unit,
    onStopUpload: () -> Unit,
    onRollbackBatch: (String) -> Unit,
) {
    val dash = state.dashboard
    when {
        state.isDashboardLoading && dash == null -> LoadingStateView(
            message = stringResource(R.string.schoolrun_common_loading),
        )

        state.dashboardError != null && dash == null -> ErrorStateView(
            title = stringResource(R.string.schoolrun_tool_title),
            message = state.dashboardError,
            retryLabel = stringResource(R.string.schoolrun_common_retry),
            onRetry = onRefresh,
        )

        dash != null -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
        ) {
            item(key = "stats") { LiveStatsCard(dash = dash) }
            item(key = "rules_and_preview") {
                RulesAndTrackPreviewCard(
                    dash = dash,
                    previewTrack = state.previewTrack,
                    isSwapping = state.isSwappingCheckpoints,
                    onSwapCheckpoints = onSwapCheckpoints,
                    onRegeneratePreview = onRegeneratePreview,
                )
            }
            item(key = "plan_form") {
                SimulationPlanCard(
                    form = state.simulationForm,
                    isUploading = state.isUploading,
                    progress = state.uploadProgress,
                    onUpdateForm = onUpdateForm,
                    onStartUpload = onStartUpload,
                    onStopUpload = onStopUpload,
                )
            }
            state.lastUploadReport?.let { report ->
                item(key = "upload_report") {
                    UploadReportCard(
                        report = report,
                        isLedgerBusy = state.isLedgerBusy,
                        onRollbackBatch = onRollbackBatch,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveStatsCard(dash: SchoolRunDashboardSnapshot) {
    val stats = dash.stats
    val required = stats.semesterRunsRequired.takeIf { it > 0 } ?: dash.rules.semesterRunsRequired ?: 0
    val progress = if (required > 0) (stats.validRuns.toFloat() / required).coerceIn(0f, 1f) else 0f

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(title = stringResource(R.string.schoolrun_stats_section))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
            ) {
                SchoolRunMetricTile(
                    label = stringResource(R.string.schoolrun_stats_valid_runs),
                    value = if (required > 0) "${stats.validRuns}/$required" else "${stats.validRuns}",
                    modifier = Modifier.weight(1f),
                )
                SchoolRunMetricTile(
                    label = stringResource(R.string.schoolrun_stats_total_runs),
                    value = "${stats.totalRuns}",
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
            ) {
                SchoolRunMetricTile(
                    label = stringResource(R.string.schoolrun_stats_total_distance),
                    value = formatRunDistance(stats.totalDistance),
                    modifier = Modifier.weight(1f),
                )
                SchoolRunMetricTile(
                    label = stringResource(R.string.schoolrun_stats_total_duration),
                    value = formatRunDurationMillis(stats.totalDuration),
                    modifier = Modifier.weight(1f),
                )
            }
            if (required > 0) {
                ToolboxLinearProgressBar(progress = progress)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RulesAndTrackPreviewCard(
    dash: SchoolRunDashboardSnapshot,
    previewTrack: SimulatedTrack?,
    isSwapping: Boolean,
    onSwapCheckpoints: () -> Unit,
    onRegeneratePreview: () -> Unit,
) {
    val rules = dash.rules
    val assigned = dash.assignedCheckpoints
    val targetDistance = assigned.requiredDistanceMeters ?: rules.distanceMeters
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(
                title = stringResource(R.string.schoolrun_rules_section),
                subtitle = assigned.groupName?.takeIf { it.isNotBlank() }?.let {
                    stringResource(R.string.schoolrun_checkpoints_group, it)
                },
                trailingContent = {
                    OutlinedButton(onClick = onSwapCheckpoints, enabled = !isSwapping) {
                        Text(stringResource(R.string.schoolrun_checkpoints_refresh))
                    }
                },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                RuleBadge(stringResource(R.string.schoolrun_rule_distance, formatRunDistance(targetDistance)))
                RuleBadge(
                    stringResource(
                        R.string.schoolrun_rule_pace,
                        formatRunPace(rules.paceMin),
                        formatRunPace(rules.paceMax),
                    ),
                )
                RuleBadge(
                    stringResource(R.string.schoolrun_rule_window, rules.timeStartLabel, rules.timeEndLabel),
                )
                rules.runsPerWeek?.let { weekly ->
                    RuleBadge(stringResource(R.string.schoolrun_rule_weekly, weekly))
                }
                RuleBadge(
                    stringResource(R.string.schoolrun_rule_checkpoints, assigned.checkpoints.size),
                )
            }
            TrackPreviewSection(
                dash = dash,
                previewTrack = previewTrack,
                onRegeneratePreview = onRegeneratePreview,
            )
        }
    }
}

@Composable
private fun TrackPreviewSection(
    dash: SchoolRunDashboardSnapshot,
    previewTrack: SimulatedTrack?,
    onRegeneratePreview: () -> Unit,
) {
    if (dash.assignedCheckpoints.checkpoints.isEmpty()) {
        Text(
            text = stringResource(R.string.schoolrun_track_preview_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    TrackPreviewCanvas(
        checkpoints = dash.assignedCheckpoints.checkpoints,
        trackPoints = previewTrack?.points.orEmpty(),
        campusZone = dash.campusZone,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (previewTrack != null) {
                stringResource(
                    R.string.schoolrun_track_preview_summary,
                    formatRunDistance(previewTrack.totalDistanceMeters),
                    formatRunPace(previewTrack.avgPaceMinPerKm),
                    formatRunDurationSeconds(previewTrack.durationSeconds.roundToLong()),
                    previewTrack.points.size,
                )
            } else {
                stringResource(R.string.schoolrun_track_preview_title)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(onClick = onRegeneratePreview) {
            Text(stringResource(R.string.schoolrun_track_preview_regenerate))
        }
    }
}

@Composable
private fun RuleBadge(text: String) {
    ToolboxStatusBadge(
        text = text,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SimulationPlanCard(
    form: SimulationFormState,
    isUploading: Boolean,
    progress: UploadProgressSnapshot?,
    onUpdateForm: ((SimulationFormState) -> SimulationFormState) -> Unit,
    onStartUpload: () -> Unit,
    onStopUpload: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(title = stringResource(R.string.schoolrun_plan_section))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                DirectionChip(form, SimulationDirection.TODAY, R.string.schoolrun_dir_today, onUpdateForm)
                DirectionChip(form, SimulationDirection.FUTURE, R.string.schoolrun_dir_future, onUpdateForm)
                DirectionChip(form, SimulationDirection.PAST, R.string.schoolrun_dir_past, onUpdateForm)
            }
            if (form.direction != SimulationDirection.TODAY) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                ) {
                    OutlinedTextField(
                        value = form.daysInput,
                        onValueChange = { v -> onUpdateForm { it.copy(daysInput = v) } },
                        label = { Text(stringResource(R.string.schoolrun_field_days)) },
                        singleLine = true,
                        enabled = !isUploading,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = form.offsetInput,
                        onValueChange = { v -> onUpdateForm { it.copy(offsetInput = v) } },
                        label = { Text(stringResource(R.string.schoolrun_field_offset)) },
                        singleLine = true,
                        enabled = !isUploading,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            SimulationNumericFields(form = form, isUploading = isUploading, onUpdateForm = onUpdateForm)
            UploadActionFooter(
                isUploading = isUploading,
                progress = progress,
                onStartUpload = onStartUpload,
                onStopUpload = onStopUpload,
            )
        }
    }
}

@Composable
private fun DirectionChip(
    form: SimulationFormState,
    target: SimulationDirection,
    labelRes: Int,
    onUpdateForm: ((SimulationFormState) -> SimulationFormState) -> Unit,
) {
    FilterChip(
        selected = form.direction == target,
        onClick = {
            onUpdateForm { prev ->
                prev.copy(
                    direction = target,
                    daysInput = if (target == SimulationDirection.TODAY) {
                        "1"
                    } else if (prev.daysInput == "1") {
                        "7"
                    } else {
                        prev.daysInput
                    },
                )
            }
        },
        label = { Text(stringResource(labelRes)) },
    )
}

@Composable
private fun SimulationNumericFields(
    form: SimulationFormState,
    isUploading: Boolean,
    onUpdateForm: ((SimulationFormState) -> SimulationFormState) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        OutlinedTextField(
            value = form.centerPaceInput,
            onValueChange = { v -> onUpdateForm { it.copy(centerPaceInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_center_pace)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = form.customDistanceInput,
            onValueChange = { v -> onUpdateForm { it.copy(customDistanceInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_distance)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.schoolrun_field_randomize),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = form.randomize,
            onCheckedChange = { checked -> onUpdateForm { it.copy(randomize = checked) } },
            enabled = !isUploading,
        )
    }
    if (form.randomize) {
        RandomizationOptionFields(form = form, isUploading = isUploading, onUpdateForm = onUpdateForm)
    } else {
        OutlinedTextField(
            value = form.fixedStartTimeInput,
            onValueChange = { v -> onUpdateForm { it.copy(fixedStartTimeInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_fixed_time)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun RandomizationOptionFields(
    form: SimulationFormState,
    isUploading: Boolean,
    onUpdateForm: ((SimulationFormState) -> SimulationFormState) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        OutlinedTextField(
            value = form.paceBandInput,
            onValueChange = { v -> onUpdateForm { it.copy(paceBandInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_pace_band)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = form.jitterMetersInput,
            onValueChange = { v -> onUpdateForm { it.copy(jitterMetersInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_jitter)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        OutlinedTextField(
            value = form.customTimeWindowInput,
            onValueChange = { v -> onUpdateForm { it.copy(customTimeWindowInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_time_window)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = form.seedInput,
            onValueChange = { v -> onUpdateForm { it.copy(seedInput = v) } },
            label = { Text(stringResource(R.string.schoolrun_field_seed)) },
            singleLine = true,
            enabled = !isUploading,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun UploadActionFooter(
    isUploading: Boolean,
    progress: UploadProgressSnapshot?,
    onStartUpload: () -> Unit,
    onStopUpload: () -> Unit,
) {
    if (isUploading && progress != null) {
        val ratio = if (progress.total > 0) progress.completed.toFloat() / progress.total else 0f
        ToolboxLinearProgressBar(progress = ratio)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {},
                enabled = false,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.schoolrun_action_uploading, progress.completed, progress.total))
            }
            OutlinedButton(onClick = onStopUpload) {
                Text(stringResource(R.string.schoolrun_action_stop_upload))
            }
        }
    } else {
        Button(
            onClick = onStartUpload,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.schoolrun_action_start_upload))
        }
    }
}

@Composable
private fun UploadReportCard(report: BatchUploadReport, isLedgerBusy: Boolean, onRollbackBatch: (String) -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(
                title = stringResource(R.string.schoolrun_upload_result_title),
                subtitle = stringResource(
                    R.string.schoolrun_upload_result_summary,
                    report.validIds.size,
                    report.requestedDays,
                    report.invalidIds.size,
                ),
                trailingContent = report.batchId?.let { bid ->
                    {
                        OutlinedButton(
                            onClick = { onRollbackBatch(bid) },
                            enabled = !isLedgerBusy,
                        ) {
                            Text(stringResource(R.string.schoolrun_upload_result_rollback_now))
                        }
                    }
                },
            )
            if (report.statsBefore != null && report.statsAfter != null) {
                Text(
                    text = stringResource(
                        R.string.schoolrun_upload_result_stats_delta,
                        report.statsBefore.validRuns,
                        report.statsAfter.validRuns,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            report.results.forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider()
                UploadDayRow(item = item)
            }
        }
    }
}

@Composable
private fun UploadDayRow(item: UploadDayResult) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatEpochDateTime(item.startTimeEpochMs),
                style = MaterialTheme.typography.titleSmall,
            )
            ToolboxStatusBadge(
                text = if (item.valid) {
                    stringResource(R.string.schoolrun_record_valid_badge)
                } else {
                    stringResource(R.string.schoolrun_record_invalid_badge)
                },
                containerColor = if (item.valid) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                },
                contentColor = if (item.valid) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                },
            )
        }
        val createdSuffix = item.serverCreatedAtEpochMs?.let {
            " · " + stringResource(R.string.schoolrun_record_created_at_fmt, formatEpochShortDateTime(it))
        }.orEmpty()
        Text(
            text = "${formatRunDistance(item.uploadedDistanceMeters)} · " +
                "${formatRunPace(item.uploadedPaceMinPerKm)}/km · " +
                "${formatRunDurationSeconds(item.uploadedDurationSeconds.roundToLong())}$createdSuffix",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val note = item.errorMessage ?: item.invalidReason
        if (!note.isNullOrBlank()) {
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (item.drift.missingFromServer) {
            Text(
                text = stringResource(R.string.schoolrun_upload_missing_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        } else if (item.drift.mismatchedFields.isNotEmpty()) {
            Text(
                text = stringResource(
                    R.string.schoolrun_upload_drift_warning,
                    item.drift.mismatchedFields.joinToString("; "),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
