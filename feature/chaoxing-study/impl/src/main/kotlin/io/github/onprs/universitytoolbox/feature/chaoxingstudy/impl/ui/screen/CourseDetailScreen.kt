package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxTheme
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxAttachment
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxChapter
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CourseDetailScreen(viewModel: CourseDetailViewModel, onPlanCreated: (String) -> Unit, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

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
                        text = state.courseName.ifBlank { stringResource(R.string.chaoxing_study_course_title) },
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
                actions = {
                    IconButton(onClick = viewModel::discoverCourse, enabled = !state.isDiscovering) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = stringResource(R.string.chaoxing_study_course_discover),
                        )
                    }
                },
            )
        },
        bottomBar = {
            CourseDetailBottomBar(
                selectedChapterCount = state.selectedChapterCount,
                pendingCount = state.pendingTaskCount,
                enabled = state.selectedChapterCount > 0 &&
                    state.pendingTaskCount > 0 &&
                    !state.isCreatingPlan &&
                    !state.isDiscovering,
                onStart = { viewModel.createAndStartPlan(onPlanCreated) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        CourseDetailBody(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            onDiscover = viewModel::discoverCourse,
            onSelectAll = viewModel::selectAllChapters,
            onClearSelection = viewModel::clearChapterSelection,
            onToggleChapter = viewModel::toggleChapter,
            onToggleKind = viewModel::toggleKind,
            onSubmitModeChange = viewModel::setSubmitMode,
        )
    }
}

@Composable
internal fun CourseDetailBody(
    state: CourseDetailUiState,
    modifier: Modifier,
    onDiscover: () -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onToggleChapter: (String) -> Unit,
    onToggleKind: (String) -> Unit,
    onSubmitModeChange: (String) -> Unit,
) {
    Column(modifier = modifier) {
        if (state.isDiscovering) {
            ToolboxLinearProgressBar(modifier = Modifier.padding(horizontal = ToolboxSpacing.medium))
        }
        if (state.chapters.isEmpty() && (state.isDiscovering || state.isInitializing)) {
            CourseDetailDiscoveringState()
            return
        }
        if (state.chapters.isEmpty()) {
            CourseDetailEmptyState(state = state, onDiscover = onDiscover)
            return
        }
        LazyColumn(
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (state.totalTaskPointCount > 0) {
                item(key = "course_progress") {
                    CourseProgressSummaryCard(
                        passedTaskPoints = state.passedTaskPointCount,
                        totalTaskPoints = state.totalTaskPointCount,
                        teacher = state.teacher,
                    )
                }
            }
            item(key = "plan_options") {
                PlanConfigCard(
                    enabledKinds = state.enabledKinds,
                    submitMode = state.workSubmitMode,
                    canSelectPending = state.pendingSelectableChapterIds.isNotEmpty(),
                    canClearSelection = state.selectedChapterIds.isNotEmpty(),
                    onToggleKind = onToggleKind,
                    onSubmitModeChange = onSubmitModeChange,
                    onSelectAll = onSelectAll,
                    onClearSelection = onClearSelection,
                )
            }
            items(
                items = state.chapters,
                key = { "${it.chapterId}_${it.sortOrder}_${it.title}" },
            ) { chapter ->
                ChapterItemCard(
                    chapter = chapter,
                    isSelected = chapter.chapterId in state.selectedChapterIds,
                    enabledKinds = state.enabledKinds,
                    onToggle = { onToggleChapter(chapter.chapterId) },
                )
            }
        }
    }
}

@Composable
private fun CourseDetailDiscoveringState() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(ToolboxSpacing.large),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
        Text(
            text = stringResource(R.string.chaoxing_study_course_discovering),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = ToolboxSpacing.medium),
        )
    }
}

@Composable
private fun CourseDetailEmptyState(state: CourseDetailUiState, onDiscover: () -> Unit) {
    val errorDetail = state.discoverError?.takeIf { it.isNotBlank() }
    val title = when {
        errorDetail != null -> stringResource(R.string.chaoxing_study_course_discover_failed_title)
        state.hasSyncedChapters -> stringResource(R.string.chaoxing_study_course_no_chapters_title)
        else -> stringResource(R.string.chaoxing_study_course_empty_title)
    }
    val description = when {
        errorDetail != null -> errorDetail
        state.hasSyncedChapters -> stringResource(R.string.chaoxing_study_course_no_chapters_desc)
        else -> stringResource(R.string.chaoxing_study_course_empty_desc)
    }
    EmptyStateView(
        title = title,
        description = description,
        icon = Icons.Outlined.AutoStories,
        actionLabel = stringResource(R.string.chaoxing_study_course_discover),
        onAction = onDiscover,
    )
}

@Composable
private fun PlanConfigCard(
    enabledKinds: Set<String>,
    submitMode: String,
    canSelectPending: Boolean,
    canClearSelection: Boolean,
    onToggleKind: (String) -> Unit,
    onSubmitModeChange: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
) {
    val allKinds = listOf(
        StudyPlanCoordinator.KIND_VIDEO,
        StudyPlanCoordinator.KIND_AUDIO,
        StudyPlanCoordinator.KIND_DOCUMENT,
        StudyPlanCoordinator.KIND_QUIZ,
    )
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Text(
                text = stringResource(R.string.chaoxing_study_course_kinds),
                style = MaterialTheme.typography.titleSmall,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                items(allKinds) { kind ->
                    FilterChip(
                        selected = kind in enabledKinds,
                        onClick = { onToggleKind(kind) },
                        label = { Text(text = stringResource(kindLabelRes(kind))) },
                    )
                }
            }
            Text(
                text = stringResource(R.string.chaoxing_study_course_submit_mode),
                style = MaterialTheme.typography.titleSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                FilterChip(
                    selected = submitMode == WorkSubmitMode.REVIEW,
                    onClick = { onSubmitModeChange(WorkSubmitMode.REVIEW) },
                    label = { Text(text = stringResource(R.string.chaoxing_study_mode_review)) },
                )
                FilterChip(
                    selected = submitMode == WorkSubmitMode.AUTO,
                    onClick = { onSubmitModeChange(WorkSubmitMode.AUTO) },
                    label = { Text(text = stringResource(R.string.chaoxing_study_mode_auto)) },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                TextButton(onClick = onSelectAll, enabled = canSelectPending) {
                    Text(text = stringResource(R.string.chaoxing_study_course_select_all))
                }
                TextButton(onClick = onClearSelection, enabled = canClearSelection) {
                    Text(text = stringResource(R.string.chaoxing_study_course_clear_selection))
                }
            }
        }
    }
}

@Composable
private fun CourseProgressSummaryCard(passedTaskPoints: Int, totalTaskPoints: Int, teacher: String) {
    val passed = passedTaskPoints.coerceIn(0, totalTaskPoints)
    val progress = passed.toFloat() / totalTaskPoints.toFloat()
    val percent = ((passed * PERCENT_SCALE) / totalTaskPoints).coerceIn(0, PERCENT_SCALE)
    val barColor = if (passed >= totalTaskPoints) {
        ToolboxTheme.extendedColors.success
    } else {
        MaterialTheme.colorScheme.primary
    }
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
                Text(
                    text = stringResource(
                        R.string.chaoxing_study_course_overall_progress,
                        passed,
                        totalTaskPoints,
                        percent,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    color = barColor,
                    modifier = Modifier.weight(1f),
                )
                if (teacher.isNotBlank()) {
                    Text(
                        text = teacher,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ToolboxLinearProgressBar(progress = progress, color = barColor)
        }
    }
}

@Composable
private fun ChapterItemCard(chapter: CxChapter, isSelected: Boolean, enabledKinds: Set<String>, onToggle: () -> Unit) {
    if (chapter.isGroup) {
        Text(
            text = "${chapter.number} ${chapter.title}".trim(),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = ToolboxSpacing.small),
        )
        return
    }
    val points = chapter.attachments.filter { it.taskPointId.isNotBlank() }
    val passed = points.count { it.passed }
    val allPassed = points.isNotEmpty() && passed >= points.size
    val pendingPoints = points.filter { !it.passed && it.kind in enabledKinds }
    val activeSelected = isSelected && !chapter.closed
    val cardColors = if (activeSelected) {
        CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
        )
    } else {
        CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    }
    val cardBorder = if (activeSelected) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        CardDefaults.outlinedCardBorder(enabled = !chapter.closed)
    }
    OutlinedCard(
        onClick = onToggle,
        enabled = !chapter.closed,
        colors = cardColors,
        border = cardBorder,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(ToolboxSpacing.mediumSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Checkbox(checked = activeSelected, onCheckedChange = { onToggle() }, enabled = !chapter.closed)
            ChapterProgressBody(
                chapter = chapter,
                points = points,
                passed = passed,
                pendingPoints = pendingPoints,
                modifier = Modifier.weight(1f),
            )
            ChapterTrailingBadge(
                closed = chapter.closed,
                allPassed = allPassed,
                pendingCount = pendingPoints.size,
                isSelected = activeSelected,
            )
        }
    }
}

@Composable
private fun ChapterProgressBody(
    chapter: CxChapter,
    points: List<CxAttachment>,
    passed: Int,
    pendingPoints: List<CxAttachment>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
        Text(
            text = "${chapter.number} ${chapter.title}".trim(),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (points.isNotEmpty()) {
            val barColor = if (passed >= points.size) {
                ToolboxTheme.extendedColors.success
            } else {
                MaterialTheme.colorScheme.primary
            }
            ToolboxLinearProgressBar(
                progress = passed.toFloat() / points.size.toFloat(),
                color = barColor,
            )
            val summaryBase = stringResource(R.string.chaoxing_study_course_chapter_summary, passed, points.size)
            val kindSummary = formatPendingKindSummary(pendingPoints)
            val summaryText = if (kindSummary.isNotBlank()) "$summaryBase · $kindSummary" else summaryBase
            Text(
                text = summaryText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ChapterTrailingBadge(closed: Boolean, allPassed: Boolean, pendingCount: Int, isSelected: Boolean) {
    when {
        closed -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_hub_course_closed),
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        pendingCount > 0 -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_course_chapter_pending, pendingCount),
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
            contentColor = if (isSelected) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        )

        allPassed -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_course_chapter_done),
            containerColor = ToolboxTheme.extendedColors.successContainer,
            contentColor = ToolboxTheme.extendedColors.onSuccessContainer,
        )
    }
}

@Composable
private fun formatPendingKindSummary(pendingPoints: List<CxAttachment>): String {
    if (pendingPoints.isEmpty()) return ""
    val counts = LinkedHashMap<String, Int>()
    for (att in pendingPoints) {
        counts[att.kind] = (counts[att.kind] ?: 0) + 1
    }
    val parts = ArrayList<String>(counts.size)
    for ((kind, count) in counts) {
        parts.add("${stringResource(kindLabelRes(kind))}×$count")
    }
    return parts.joinToString(separator = " · ")
}

@Composable
private fun CourseDetailBottomBar(
    selectedChapterCount: Int,
    pendingCount: Int,
    enabled: Boolean,
    onStart: () -> Unit,
) {
    Surface(tonalElevation = ToolboxSpacing.extraSmall) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val statusText = if (selectedChapterCount > 0) {
                stringResource(R.string.chaoxing_study_course_selected_pending, selectedChapterCount, pendingCount)
            } else {
                stringResource(R.string.chaoxing_study_course_selected_none)
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onStart, enabled = enabled) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Text(
                    text = stringResource(R.string.chaoxing_study_course_start_plan),
                    modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
                )
            }
        }
    }
}

private const val PERCENT_SCALE = 100
