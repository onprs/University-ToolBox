package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxTheme
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.PlanRunnerUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.PlanRunnerViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlanRunnerScreen(viewModel: PlanRunnerViewModel, onOpenWorkReview: (String) -> Unit, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showPacingPanel by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.plan?.courseName ?: stringResource(R.string.chaoxing_study_runner_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.chaoxing_study_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        PlanRunnerContent(
            state = state,
            showPacingPanel = showPacingPanel,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            onPause = viewModel::pausePlan,
            onResume = viewModel::resumePlan,
            onStop = viewModel::stopPlan,
            onTogglePacing = { showPacingPanel = !showPacingPanel },
            onApplyPacing = viewModel::updatePacing,
            onOpenWorkReview = onOpenWorkReview,
            onVerifyTask = viewModel::verifyTask,
        )
    }
}

@Composable
private fun PlanRunnerContent(
    state: PlanRunnerUiState,
    showPacingPanel: Boolean,
    modifier: Modifier,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onTogglePacing: () -> Unit,
    onApplyPacing: (Int, Int, Int, Long) -> Unit,
    onOpenWorkReview: (String) -> Unit,
    onVerifyTask: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
        modifier = modifier,
    ) {
        if (state.pausedBySystemTimeout) {
            item(key = "timeout_banner") {
                Surface(
                    color = ToolboxTheme.extendedColors.warningContainer,
                    contentColor = ToolboxTheme.extendedColors.onWarningContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.chaoxing_study_runner_timeout_banner),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(ToolboxSpacing.mediumSmall),
                    )
                }
            }
        }
        state.plan?.let { plan ->
            item(key = "plan_summary") {
                PlanSummaryCard(plan, onPause, onResume, onStop, onTogglePacing)
            }
        }
        if (showPacingPanel) {
            item(key = "pacing_panel") {
                PacingEditorCard(settings = state.settings, onApply = onApplyPacing)
            }
        }
        item(key = "tasks_header") {
            ToolboxSectionHeader(title = stringResource(R.string.chaoxing_study_runner_tasks))
        }
        items(state.tasks, key = { it.taskId }) { task ->
            StudyTaskCard(
                task = task,
                isVerifying = state.verifyingTaskId == task.taskId,
                onReview = { onOpenWorkReview(task.taskId) },
                onVerify = { onVerifyTask(task.taskId) },
            )
        }
        if (state.logs.isNotEmpty()) {
            item(key = "logs_header") {
                ToolboxSectionHeader(title = stringResource(R.string.chaoxing_study_runner_logs))
            }
            items(state.logs.take(MAX_VISIBLE_LOGS), key = { it.id }) { log ->
                RunLogRow(log = log)
            }
        }
    }
}

@Composable
private fun PlanSummaryCard(
    plan: StudyPlanEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onTogglePacing: () -> Unit,
) {
    val (bg, fg) = statusBadgeColors(plan.status)
    val progress = if (plan.totalTasks > 0) plan.completedTasks.toFloat() / plan.totalTasks.toFloat() else 0f
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(
                        R.string.chaoxing_study_hub_plan_progress,
                        plan.completedTasks,
                        plan.totalTasks,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                ToolboxStatusBadge(
                    text = stringResource(planStatusLabelRes(plan.status)),
                    containerColor = bg,
                    contentColor = fg,
                )
            }
            ToolboxLinearProgressBar(progress = progress)
            if (plan.lastMessage.isNotBlank()) {
                Text(
                    text = plan.lastMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                if (plan.status == StudyPlanStatus.RUNNING) {
                    FilledTonalButton(onClick = onPause) {
                        Icon(Icons.Outlined.Pause, contentDescription = null)
                        Text(text = stringResource(R.string.chaoxing_study_runner_pause))
                    }
                } else if (plan.status != StudyPlanStatus.COMPLETED) {
                    Button(onClick = onResume) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                        Text(text = stringResource(R.string.chaoxing_study_runner_resume))
                    }
                }
                if (plan.status == StudyPlanStatus.RUNNING || plan.status == StudyPlanStatus.PAUSED) {
                    OutlinedButton(onClick = onStop) {
                        Icon(Icons.Outlined.Stop, contentDescription = null)
                        Text(text = stringResource(R.string.chaoxing_study_runner_stop))
                    }
                }
                TextButton(onClick = onTogglePacing) {
                    Text(text = stringResource(R.string.chaoxing_study_runner_pacing_title))
                }
            }
        }
    }
}

@Composable
private fun PacingEditorCard(
    settings: StudyRuntimeSettings,
    onApply: (global: Int, perAccount: Int, tiku: Int, intervalMs: Long) -> Unit,
) {
    var globalVal by remember(settings.globalConcurrency) { mutableFloatStateOf(settings.globalConcurrency.toFloat()) }
    var accountVal by remember(settings.perAccountConcurrency) {
        mutableFloatStateOf(settings.perAccountConcurrency.toFloat())
    }
    var tikuVal by remember(settings.tikuConcurrency) { mutableFloatStateOf(settings.tikuConcurrency.toFloat()) }
    var intervalVal by remember(settings.requestIntervalMs) {
        mutableFloatStateOf(settings.requestIntervalMs.toFloat())
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Text(
                text = "${stringResource(R.string.chaoxing_study_settings_global_conc)}: ${globalVal.roundToInt()}",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = globalVal,
                onValueChange = { globalVal = it },
                valueRange = 1f..StudyRuntimeSettings.MAX_GLOBAL_CONCURRENCY.toFloat(),
            )
            Text(
                text = "${stringResource(R.string.chaoxing_study_settings_account_conc)}: ${accountVal.roundToInt()}",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = accountVal,
                onValueChange = { accountVal = it },
                valueRange = 1f..StudyRuntimeSettings.MAX_PER_ACCOUNT_CONCURRENCY.toFloat(),
            )
            Text(
                text = "${stringResource(R.string.chaoxing_study_settings_tiku_conc)}: ${tikuVal.roundToInt()}",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = tikuVal,
                onValueChange = { tikuVal = it },
                valueRange = 1f..StudyRuntimeSettings.MAX_TIKU_CONCURRENCY.toFloat(),
            )
            Text(
                text = "${stringResource(R.string.chaoxing_study_settings_interval)}: ${intervalVal.roundToInt()} ms",
                style = MaterialTheme.typography.bodySmall,
            )
            val minInterval = StudyRuntimeSettings.MIN_INTERVAL_MS.toFloat()
            val maxInterval = StudyRuntimeSettings.MAX_INTERVAL_MS.toFloat()
            Slider(
                value = intervalVal,
                onValueChange = { intervalVal = it },
                valueRange = minInterval..maxInterval,
            )
            Button(
                onClick = {
                    onApply(
                        globalVal.roundToInt(),
                        accountVal.roundToInt(),
                        tikuVal.roundToInt(),
                        intervalVal.roundToInt().toLong(),
                    )
                },
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(text = stringResource(R.string.chaoxing_study_save))
            }
        }
    }
}

@Composable
private fun StudyTaskCard(task: StudyTaskEntity, isVerifying: Boolean, onReview: () -> Unit, onVerify: () -> Unit) {
    val (bg, fg) = statusBadgeColors(task.status)
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.mediumSmall),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${stringResource(kindLabelRes(task.kind))} · ${task.title}",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ToolboxStatusBadge(
                    text = stringResource(taskStatusLabelRes(task.status)),
                    containerColor = bg,
                    contentColor = fg,
                )
            }
            if (task.durationSec > 0 && task.kind in setOf("video", "audio")) {
                ToolboxLinearProgressBar(
                    progress = task.playedSec.toFloat() / task.durationSec.toFloat().coerceAtLeast(1f),
                )
            }
            if (task.failureDetail.isNotBlank()) {
                Text(
                    text = task.failureDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                if (task.status == StudyTaskStatus.WAITING_REVIEW || task.kind == "quiz") {
                    TextButton(onClick = onReview) {
                        Text(text = stringResource(R.string.chaoxing_study_runner_review_action))
                    }
                }
                if (task.status == StudyTaskStatus.SUBMISSION_UNKNOWN || task.status == StudyTaskStatus.FAILED) {
                    TextButton(onClick = onVerify, enabled = !isVerifying) {
                        Text(text = stringResource(R.string.chaoxing_study_runner_verify_action))
                    }
                }
            }
        }
    }
}

@Composable
private fun RunLogRow(log: StudyRunLogEntity) {
    Text(
        text = "[${log.level}] ${log.message}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

private const val MAX_VISIBLE_LOGS = 20
