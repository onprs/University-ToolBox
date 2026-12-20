package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatEpochFullDateTime
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDistance
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunDurationMillis
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.formatRunPace
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunRecordDetailViewModel

@Composable
fun SchoolRunRecordDetailScreen(viewModel: SchoolRunRecordDetailViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (msg != null) {
            val resolved = msg.resolve(context)
            if (resolved.isNotBlank()) snackbarHostState.showSnackbar(resolved)
            viewModel.clearMessage()
        }
    }
    LaunchedEffect(state.deletedSuccessfully) {
        if (state.deletedSuccessfully) onBack()
    }

    Scaffold(
        topBar = { RecordDetailTopBar(onBack = onBack, onRefresh = viewModel::refresh) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .consumeWindowInsets(innerPadding)

        when {
            state.isLoading -> LoadingStateView(
                message = stringResource(R.string.schoolrun_common_loading),
                modifier = contentModifier,
            )

            state.errorMessage != null -> ErrorStateView(
                title = stringResource(R.string.schoolrun_detail_title),
                message = state.errorMessage,
                retryLabel = stringResource(R.string.schoolrun_common_retry),
                onRetry = viewModel::refresh,
                modifier = contentModifier,
            )

            state.record == null -> EmptyStateView(
                title = stringResource(R.string.schoolrun_detail_not_found),
                modifier = contentModifier,
            )

            else -> RecordDetailBody(
                record = state.record!!,
                isDeleting = state.isDeleting,
                onRequestDelete = { showDeleteConfirm = true },
                modifier = contentModifier,
            )
        }
    }

    val record = state.record
    if (showDeleteConfirm && record != null) {
        RecordDeleteConfirmDialog(
            record = record,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = {
                showDeleteConfirm = false
                viewModel.deleteRecord()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecordDetailTopBar(onBack: () -> Unit, onRefresh: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.schoolrun_detail_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.schoolrun_nav_back),
                )
            }
        },
        actions = {
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.schoolrun_nav_refresh),
                )
            }
        },
    )
}

@Composable
private fun RecordDeleteConfirmDialog(record: SunshineRunRecordDto, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schoolrun_record_delete_title)) },
        text = {
            Text(
                stringResource(
                    R.string.schoolrun_record_delete_msg,
                    formatEpochFullDateTime(record.startTime),
                    formatRunDistance(record.totalDistance),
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
private fun RecordDetailBody(
    record: SunshineRunRecordDto,
    isDeleting: Boolean,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
    ) {
        item(key = "summary") {
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(ToolboxSpacing.medium),
                    verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                ) {
                    RecordValidityBadge(valid = record.valid)
                    RecordIdentityAndMetricsSection(record = record)
                    RecordTimeAndReviewSection(record = record)
                }
            }
        }
        item(key = "delete") {
            FilledTonalButton(
                onClick = onRequestDelete,
                enabled = !isDeleting,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                Text(
                    text = stringResource(R.string.schoolrun_detail_delete_action),
                    modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
                )
            }
        }
    }
}

@Composable
private fun RecordValidityBadge(valid: Boolean) {
    ToolboxStatusBadge(
        text = if (valid) {
            stringResource(R.string.schoolrun_record_valid_badge)
        } else {
            stringResource(R.string.schoolrun_record_invalid_badge)
        },
        containerColor = if (valid) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        contentColor = if (valid) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
    )
}

@Composable
private fun RecordIdentityAndMetricsSection(record: SunshineRunRecordDto) {
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_record_id), record.id)
    DetailFieldRow(
        stringResource(R.string.schoolrun_detail_field_student),
        listOf(record.userName, record.studentId, record.className.orEmpty())
            .filter { it.isNotBlank() }
            .joinToString(" · "),
    )
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_distance), formatRunDistance(record.totalDistance))
    DetailFieldRow(
        stringResource(R.string.schoolrun_detail_field_duration),
        formatRunDurationMillis(record.totalDuration),
    )
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_pace), "${formatRunPace(record.avgPace)}/km")
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_calories), "${record.calories} kcal")
    DetailFieldRow(
        stringResource(R.string.schoolrun_detail_field_checkpoints),
        "${record.checkPointsCount} / ${record.totalCheckPoints}",
    )
}

@Composable
private fun RecordTimeAndReviewSection(record: SunshineRunRecordDto) {
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_start), formatEpochFullDateTime(record.startTime))
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_end), formatEpochFullDateTime(record.endTime))
    record.createdAt?.takeIf { it > 0L }?.let { created ->
        DetailFieldRow(stringResource(R.string.schoolrun_detail_field_created), formatEpochFullDateTime(created))
    }
    if (!record.invalidReason.isNullOrBlank()) {
        DetailFieldRow(stringResource(R.string.schoolrun_detail_field_invalid_reason), record.invalidReason)
    }
    val reviewLabel = when (record.manualReviewStatus) {
        REVIEW_PENDING -> stringResource(R.string.schoolrun_detail_review_pending)
        REVIEW_APPROVED -> stringResource(R.string.schoolrun_detail_review_approved)
        REVIEW_REJECTED -> stringResource(R.string.schoolrun_detail_review_rejected)
        else -> stringResource(R.string.schoolrun_detail_review_none)
    }
    val reviewText = listOf(reviewLabel, record.manualReviewRemark.orEmpty())
        .filter { it.isNotBlank() }
        .joinToString(" · ")
    DetailFieldRow(stringResource(R.string.schoolrun_detail_field_review), reviewText)
}

@Composable
private fun DetailFieldRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value.ifBlank { "-" },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private const val REVIEW_PENDING = 1
private const val REVIEW_APPROVED = 2
private const val REVIEW_REJECTED = 3
