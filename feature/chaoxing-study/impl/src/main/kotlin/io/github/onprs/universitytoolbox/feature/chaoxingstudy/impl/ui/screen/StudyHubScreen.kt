package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxRadius
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxTheme
import io.github.onprs.universitytoolbox.core.license.api.AccessDecision
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.ui.DevStubBanner
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.LockedToolCard
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyCourseOrdering
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudyHubScreen(viewModel: StudyHubViewModel, onNavigate: (ChaoxingStudyNavKey) -> Unit, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    val openChaoxingAccounts = {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ChaoxingAccountSessionProvider.ACCOUNTS_DEEP_LINK))
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { context.startActivity(intent) }
        Unit
    }

    Scaffold(
        topBar = {
            StudyHubTopBar(
                canRefresh = state.selectedAccount != null && state.accessDecision is AccessDecision.Granted,
                isSyncing = state.isSyncingCourses,
                onBack = onBack,
                onOpenModels = { onNavigate(ChaoxingStudyNavKey.TikuModels) },
                onOpenSettings = { onNavigate(ChaoxingStudyNavKey.CacheAndUsage) },
                onOpenAccounts = openChaoxingAccounts,
                onRefresh = viewModel::syncCourses,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        StudyHubBody(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            onSelectAccount = viewModel::selectAccount,
            onSearchChange = viewModel::updateSearchQuery,
            onSyncCourses = viewModel::syncCourses,
            onOpenAccounts = openChaoxingAccounts,
            onOpenCourse = { course ->
                val selectedId = state.selectedAccount?.accountId
                if (selectedId == null || course.accountId == selectedId) {
                    onNavigate(
                        ChaoxingStudyNavKey.CourseDetail(
                            accountId = course.accountId,
                            courseId = course.courseId,
                            clazzId = course.clazzId,
                            cpi = course.cpi,
                            courseName = course.title,
                        ),
                    )
                }
            },
            onOpenPlan = { planId -> onNavigate(ChaoxingStudyNavKey.PlanRunner(planId)) },
            onPausePlan = viewModel::pausePlan,
            onResumePlan = viewModel::resumePlan,
            onDeletePlan = viewModel::deletePlan,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudyHubTopBar(
    canRefresh: Boolean,
    isSyncing: Boolean,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccounts: () -> Unit,
    onRefresh: () -> Unit,
) {
    TopAppBar(
        title = { Text(text = stringResource(R.string.chaoxing_study_hub_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.chaoxing_study_back),
                )
            }
        },
        actions = {
            IconButton(onClick = onOpenModels) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = stringResource(R.string.chaoxing_study_hub_models_action),
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = stringResource(R.string.chaoxing_study_hub_settings_action),
                )
            }
            IconButton(onClick = onOpenAccounts) {
                Icon(
                    imageVector = Icons.Outlined.ManageAccounts,
                    contentDescription = stringResource(R.string.chaoxing_study_hub_manage_accounts),
                )
            }
            if (canRefresh) {
                IconButton(onClick = onRefresh, enabled = !isSyncing) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.chaoxing_study_refresh),
                    )
                }
            }
        },
    )
}

@Composable
private fun StudyHubBody(
    state: StudyHubUiState,
    modifier: Modifier,
    onSelectAccount: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onSyncCourses: () -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenCourse: (StudyCourseSnapshotEntity) -> Unit,
    onOpenPlan: (String) -> Unit,
    onPausePlan: (String) -> Unit,
    onResumePlan: (String) -> Unit,
    onDeletePlan: (String) -> Unit,
) {
    Column(modifier = modifier) {
        DevStubBanner(licenseState = state.licenseState)
        val decision = state.accessDecision
        if (decision is AccessDecision.Denied) {
            LockedToolCard(
                toolTitle = stringResource(R.string.chaoxing_study_tool_title),
                toolDescription = stringResource(R.string.chaoxing_study_tool_description),
                requiredTier = LicenseTier.PRO,
                denialReason = decision.reason,
                isRemoteDisabled = state.isRemoteDisabled,
                modifier = Modifier.padding(ToolboxSpacing.medium),
            )
            return
        }
        if (state.isSyncingCourses) {
            ToolboxLinearProgressBar(modifier = Modifier.padding(horizontal = ToolboxSpacing.medium))
        }
        if (state.accounts.isEmpty()) {
            EmptyStateView(
                title = stringResource(R.string.chaoxing_study_hub_no_account_title),
                description = stringResource(R.string.chaoxing_study_hub_no_account_desc),
                icon = Icons.Outlined.ManageAccounts,
                actionLabel = stringResource(R.string.chaoxing_study_hub_manage_accounts),
                onAction = onOpenAccounts,
            )
            return
        }
        StudyHubList(
            state = state,
            onSelectAccount = onSelectAccount,
            onSearchChange = onSearchChange,
            onSyncCourses = onSyncCourses,
            onOpenCourse = onOpenCourse,
            onOpenPlan = onOpenPlan,
            onPausePlan = onPausePlan,
            onResumePlan = onResumePlan,
            onDeletePlan = onDeletePlan,
        )
    }
}

@Composable
private fun StudyHubList(
    state: StudyHubUiState,
    onSelectAccount: (String) -> Unit,
    onSearchChange: (String) -> Unit,
    onSyncCourses: () -> Unit,
    onOpenCourse: (StudyCourseSnapshotEntity) -> Unit,
    onOpenPlan: (String) -> Unit,
    onPausePlan: (String) -> Unit,
    onResumePlan: (String) -> Unit,
    onDeletePlan: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "accounts") {
            AccountChipStrip(
                accounts = state.accounts,
                selectedId = state.selectedAccount?.accountId,
                onSelect = onSelectAccount,
            )
        }
        if (state.plans.isNotEmpty()) {
            item(key = "plans_header") {
                ToolboxSectionHeader(title = stringResource(R.string.chaoxing_study_hub_active_plans))
            }
            items(state.plans, key = { "plan_${it.planId}" }) { plan ->
                StudyPlanCard(
                    plan = plan,
                    onClick = { onOpenPlan(plan.planId) },
                    onPause = { onPausePlan(plan.planId) },
                    onResume = { onResumePlan(plan.planId) },
                    onDelete = { onDeletePlan(plan.planId) },
                )
            }
        }
        item(key = "courses_header") {
            ToolboxSectionHeader(title = stringResource(R.string.chaoxing_study_hub_courses))
        }
        item(key = "search") {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchChange,
                singleLine = true,
                placeholder = { Text(text = stringResource(R.string.chaoxing_study_hub_search_courses)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.courses.isEmpty() && (state.isSyncingCourses || !state.isCoursesLoaded)) {
            item(key = "syncing_courses") {
                SyncingCoursesCard()
            }
        } else if (state.filteredCourses.isEmpty() && state.searchQuery.isNotBlank() && state.courses.isNotEmpty()) {
            item(key = "search_empty") {
                EmptyStateView(
                    title = stringResource(R.string.chaoxing_study_hub_search_empty_title),
                    description = stringResource(R.string.chaoxing_study_hub_search_empty_desc),
                    icon = Icons.Outlined.Search,
                )
            }
        } else if (state.filteredCourses.isEmpty()) {
            item(key = "no_courses") {
                EmptyStateView(
                    title = stringResource(R.string.chaoxing_study_hub_no_courses_title),
                    description = stringResource(R.string.chaoxing_study_hub_no_courses_desc),
                    icon = Icons.Outlined.AutoStories,
                    actionLabel = stringResource(R.string.chaoxing_study_refresh),
                    onAction = onSyncCourses,
                )
            }
        } else {
            items(
                items = state.filteredCourses,
                key = { "course_${it.accountId}_${it.courseId}_${it.clazzId}" },
            ) { course ->
                val key = StudyHubUiState.courseKey(course)
                CourseSnapshotCard(
                    course = course,
                    isSyncingProgress = key in state.syncingProgressCourseKeys,
                    onClick = { onOpenCourse(course) },
                )
            }
        }
    }
}

@Composable
private fun SyncingCoursesCard() {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text(
                text = stringResource(R.string.chaoxing_study_hub_syncing_courses),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AccountChipStrip(accounts: List<ChaoxingSharedAccount>, selectedId: String?, onSelect: (String) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        items(accounts, key = { it.accountId }) { account ->
            val label = account.displayName.ifBlank { account.maskedAccount }
            FilterChip(
                selected = account.accountId == selectedId,
                onClick = { onSelect(account.accountId) },
                label = { Text(text = label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

@Composable
private fun StudyPlanCard(
    plan: StudyPlanEntity,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val (badgeBg, badgeFg) = statusBadgeColors(plan.status)
    val progress = if (plan.totalTasks > 0) plan.completedTasks.toFloat() / plan.totalTasks.toFloat() else 0f
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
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
                    text = plan.courseName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ToolboxStatusBadge(
                    text = stringResource(planStatusLabelRes(plan.status)),
                    containerColor = badgeBg,
                    contentColor = badgeFg,
                )
            }
            ToolboxLinearProgressBar(progress = progress)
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row {
                    if (plan.status == StudyPlanStatus.RUNNING) {
                        IconButton(onClick = onPause) {
                            Icon(
                                imageVector = Icons.Outlined.Pause,
                                contentDescription = stringResource(R.string.chaoxing_study_runner_pause),
                            )
                        }
                    } else if (plan.status != StudyPlanStatus.COMPLETED) {
                        IconButton(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = stringResource(R.string.chaoxing_study_runner_resume),
                            )
                        }
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.chaoxing_study_delete),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CourseSnapshotCard(course: StudyCourseSnapshotEntity, isSyncingProgress: Boolean, onClick: () -> Unit) {
    val isClosed = course.platformState == StudyCourseOrdering.STATE_CLOSED
    val pendingPoints = StudyCourseOrdering.pendingTaskPointCount(course)
    val isCompleted = StudyCourseOrdering.isCompleted(course)
    val displayTeacher = StudyCourseOrdering.sanitizeTeacher(course.teacher)
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (course.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = course.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 72.dp, height = 52.dp)
                            .clip(RoundedCornerShape(ToolboxRadius.chip)),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.School,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
                ) {
                    Text(
                        text = course.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (displayTeacher.isNotBlank()) {
                        Text(
                            text = displayTeacher,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                CourseStatusBadge(
                    isClosed = isClosed,
                    pendingPoints = pendingPoints,
                    isCompleted = isCompleted,
                )
            }
            CourseProgressSection(
                course = course,
                isSyncingProgress = isSyncingProgress,
            )
        }
    }
}

@Composable
private fun CourseStatusBadge(isClosed: Boolean, pendingPoints: Int, isCompleted: Boolean) {
    when {
        isClosed -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_hub_course_closed),
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        pendingPoints > 0 -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_course_chapter_pending, pendingPoints),
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )

        isCompleted -> ToolboxStatusBadge(
            text = stringResource(R.string.chaoxing_study_hub_course_completed),
            containerColor = ToolboxTheme.extendedColors.successContainer,
            contentColor = ToolboxTheme.extendedColors.onSuccessContainer,
        )
    }
}

@Composable
private fun CourseProgressSection(course: StudyCourseSnapshotEntity, isSyncingProgress: Boolean) {
    val hasSyncedDetail = StudyCourseOrdering.hasSyncedProgress(course = course)
    when {
        course.totalTaskPoints > 0 -> {
            val passed = course.passedTaskPoints.coerceIn(0, course.totalTaskPoints)
            val progress = passed.toFloat() / course.totalTaskPoints.toFloat()
            val percent = ((passed * PERCENT_SCALE) / course.totalTaskPoints).coerceIn(0, PERCENT_SCALE)
            val barColor = if (passed >= course.totalTaskPoints) {
                ToolboxTheme.extendedColors.success
            } else {
                MaterialTheme.colorScheme.primary
            }
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
                ToolboxLinearProgressBar(progress = progress, color = barColor)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            R.string.chaoxing_study_hub_course_progress,
                            passed,
                            course.totalTaskPoints,
                            percent,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = barColor,
                    )
                    if (isSyncingProgress) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    }
                }
            }
        }

        hasSyncedDetail -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.chaoxing_study_hub_course_no_tasks),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isSyncingProgress) {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                }
            }
        }

        isSyncingProgress -> {
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
                ToolboxLinearProgressBar()
                Text(
                    text = stringResource(R.string.chaoxing_study_hub_course_syncing_progress),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private const val PERCENT_SCALE = 100
