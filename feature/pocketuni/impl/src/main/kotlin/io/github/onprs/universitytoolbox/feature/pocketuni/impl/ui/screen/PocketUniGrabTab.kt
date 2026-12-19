package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskStatus
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabMessageCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState

@Composable
internal fun PocketUniGrabTab(
    state: PocketUniHomeUiState,
    onCreateTask: () -> Unit,
    onStopTask: (String) -> Unit,
    onDeleteTask: (String) -> Unit,
    onClearFinished: () -> Unit,
    onInspectEvents: (String?) -> Unit,
) {
    if (state.grabTasks.isEmpty()) {
        EmptyStateView(
            title = stringResource(R.string.pocketuni_grab_empty_title),
            description = stringResource(R.string.pocketuni_grab_empty_desc),
            icon = Icons.Outlined.Bolt,
            actionLabel = stringResource(R.string.pocketuni_grab_create_action),
            onAction = onCreateTask,
        )
    } else {
        val hasFinished = state.grabTasks.any { it.status != PocketUniGrabTaskStatus.RUNNING }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            item(key = "header") {
                ToolboxSectionHeader(
                    title = stringResource(R.string.pocketuni_tab_grab),
                    trailingContent = if (hasFinished) {
                        {
                            TextButton(onClick = onClearFinished) {
                                Text(stringResource(R.string.pocketuni_grab_clear_finished))
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            items(state.grabTasks, key = { it.id }) { task ->
                GrabTaskCard(
                    task = task,
                    onStop = { onStopTask(task.id) },
                    onDelete = { onDeleteTask(task.id) },
                    onInspectEvents = { onInspectEvents(task.id) },
                )
            }
        }
    }

    if (state.inspectingTaskId != null) {
        GrabEventsDialog(
            events = state.inspectingEvents,
            onDismiss = { onInspectEvents(null) },
        )
    }
}

@Composable
private fun GrabTaskCard(
    task: PocketUniGrabTaskEntity,
    onStop: () -> Unit,
    onDelete: () -> Unit,
    onInspectEvents: () -> Unit,
) {
    val context = LocalContext.current
    val isRunning = task.status == PocketUniGrabTaskStatus.RUNNING
    val statusRes = grabStatusLabelRes(task.status)
    val statusColors = grabStatusColors(task.status)
    val resolvedTitle = PocketUniGrabMessageCodec.resolve(context, task.title)
    val resolvedLastMessage = PocketUniGrabMessageCodec.resolve(context, task.lastMessage)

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
                Text(text = resolvedTitle, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
                    if (task.dryRun) {
                        ToolboxStatusBadge(
                            text = stringResource(R.string.pocketuni_grab_dry_run_badge),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                    ToolboxStatusBadge(
                        text = stringResource(statusRes),
                        containerColor = statusColors.first,
                        contentColor = statusColors.second,
                    )
                }
            }
            Text(
                text = stringResource(
                    R.string.pocketuni_grab_stats_summary,
                    task.scheduled,
                    task.joined,
                    task.attempts,
                    task.failed,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (resolvedLastMessage.isNotBlank()) {
                Text(text = resolvedLastMessage, style = MaterialTheme.typography.bodySmall)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = onInspectEvents) { Text(stringResource(R.string.pocketuni_grab_view_events)) }
                if (isRunning) {
                    FilledTonalButton(onClick = onStop) { Text(stringResource(R.string.pocketuni_grab_stop)) }
                } else {
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.pocketuni_common_delete),
                        )
                    }
                }
            }
        }
    }
}

private fun grabStatusLabelRes(status: String): Int = when (status) {
    PocketUniGrabTaskStatus.RUNNING -> R.string.pocketuni_grab_status_running
    PocketUniGrabTaskStatus.COMPLETED -> R.string.pocketuni_grab_status_completed
    PocketUniGrabTaskStatus.CANCELLED -> R.string.pocketuni_grab_status_cancelled
    else -> R.string.pocketuni_grab_status_failed
}

@Composable
private fun grabStatusColors(status: String) = when (status) {
    PocketUniGrabTaskStatus.RUNNING ->
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    PocketUniGrabTaskStatus.COMPLETED ->
        MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    PocketUniGrabTaskStatus.FAILED ->
        MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun GrabEventsDialog(events: List<PocketUniGrabEventEntity>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pocketuni_grab_events_title)) },
        text = {
            if (events.isEmpty()) {
                Text(
                    text = stringResource(R.string.pocketuni_grab_events_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                ) {
                    itemsIndexed(events, key = { idx, ev -> "${ev.taskId}_${idx}_${ev.seq}" }) { _, event ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val eventLabel = stringResource(
                                PocketUniGrabMessageCodec.eventTypeLabelRes(event.eventType),
                            )
                            val titleLine = listOfNotNull(
                                "#${event.seq}",
                                event.activityName.takeIf { it.isNotBlank() },
                                eventLabel,
                            ).joinToString(" · ")
                            Text(text = titleLine, style = MaterialTheme.typography.labelMedium)
                            val resolvedMsg = PocketUniGrabMessageCodec.resolve(context, event.message)
                            if (resolvedMsg.isNotBlank()) {
                                Text(
                                    text = resolvedMsg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (event.error.isNotBlank()) {
                                Text(
                                    text = event.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.pocketuni_common_close))
            }
        },
    )
}
