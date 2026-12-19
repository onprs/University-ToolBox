package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.CacheAndUsageScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.CourseDetailScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.PlanRunnerScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.StudyHubScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.TikuModelsScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.WorkReviewScreen
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CacheAndUsageViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.PlanRunnerViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.TikuModelsViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.WorkReviewViewModel
import kotlinx.serialization.json.Json

/**
 * 学习通课程学习模块自包含 Navigation 3 子路由容器。
 */
@Composable
fun ChaoxingStudyRootFlow(initialRoute: ChaoxingStudyNavKey = ChaoxingStudyNavKey.StudyHub, onExitToHost: () -> Unit) {
    ChaoxingStudySubNavigationContainer(
        initialRoute = initialRoute,
        onExitToHost = onExitToHost,
    ) { onNavigate, onBack ->
        registerStudySubEntries(onNavigate = onNavigate, onBack = onBack)
    }
}

@Composable
internal fun ChaoxingStudySubNavigationContainer(
    initialRoute: ChaoxingStudyNavKey,
    onExitToHost: () -> Unit,
    registerEntries: EntryProviderScope<NavKey>.(
        onNavigate: (ChaoxingStudyNavKey) -> Unit,
        onBack: () -> Unit,
    ) -> Unit,
) {
    val currentOnExitToHost by rememberUpdatedState(onExitToHost)
    val subBackStack = rememberSaveable(initialRoute, saver = chaoxingStudySubBackStackSaver()) {
        mutableStateListOf<NavKey>(initialRoute)
    }
    val popSubRoute = remember(subBackStack) {
        {
            if (subBackStack.size > 1) {
                subBackStack.removeAt(subBackStack.lastIndex)
                Unit
            } else {
                currentOnExitToHost()
            }
        }
    }
    val provider = remember(subBackStack, registerEntries) {
        entryProvider {
            registerEntries(
                { target -> subBackStack.pushStudyRoute(target) },
                popSubRoute,
            )
        }
    }

    BackHandler(enabled = subBackStack.size > 1, onBack = popSubRoute)

    NavDisplay(
        backStack = subBackStack,
        onBack = popSubRoute,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = provider,
    )
}

internal fun SnapshotStateList<NavKey>.pushStudyRoute(target: ChaoxingStudyNavKey) {
    if (lastOrNull() == target) return
    add(target)
}

internal fun chaoxingStudySubBackStackSaver(): Saver<SnapshotStateList<NavKey>, ArrayList<String>> = Saver(
    save = { stateList ->
        val encoded = ArrayList<String>(stateList.size)
        for (entry in stateList) {
            if (entry is ChaoxingStudyNavKey) {
                encoded.add(Json.encodeToString(ChaoxingStudyNavKey.serializer(), entry))
            }
        }
        encoded
    },
    restore = { savedList ->
        val decoded = savedList.mapNotNull { raw ->
            runCatching { Json.decodeFromString(ChaoxingStudyNavKey.serializer(), raw) }.getOrNull()
        }
        if (decoded.isEmpty()) null else mutableStateListOf<NavKey>().apply { addAll(decoded) }
    },
)

/**
 * 向宿主 `EntryProviderScope<NavKey>` 注册学习通课程学习全量路由入口。
 */
fun EntryProviderScope<NavKey>.installChaoxingStudyEntries() {
    entry<ChaoxingStudyNavKey.StudyHub> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = ChaoxingStudyNavKey.StudyHub,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<ChaoxingStudyNavKey.CourseDetail> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<ChaoxingStudyNavKey.PlanRunner> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<ChaoxingStudyNavKey.WorkReview> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<ChaoxingStudyNavKey.TikuModels> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = ChaoxingStudyNavKey.TikuModels,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<ChaoxingStudyNavKey.CacheAndUsage> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        ChaoxingStudyRootFlow(
            initialRoute = ChaoxingStudyNavKey.CacheAndUsage,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
}

private fun EntryProviderScope<NavKey>.registerStudySubEntries(
    onNavigate: (ChaoxingStudyNavKey) -> Unit,
    onBack: () -> Unit,
) {
    entry<ChaoxingStudyNavKey.StudyHub> {
        val viewModel: StudyHubViewModel = hiltViewModel()
        StudyHubScreen(viewModel = viewModel, onNavigate = onNavigate, onBack = onBack)
    }

    entry<ChaoxingStudyNavKey.CourseDetail> { key ->
        val viewModel = hiltViewModel<CourseDetailViewModel, CourseDetailViewModel.Factory>(
            key = "cxs_course_${key.accountId}_${key.courseId}_${key.clazzId}",
            creationCallback = { factory -> factory.create(key) },
        )
        CourseDetailScreen(
            viewModel = viewModel,
            onPlanCreated = { planId -> onNavigate(ChaoxingStudyNavKey.PlanRunner(planId)) },
            onBack = onBack,
        )
    }

    entry<ChaoxingStudyNavKey.PlanRunner> { key ->
        val viewModel = hiltViewModel<PlanRunnerViewModel, PlanRunnerViewModel.Factory>(
            key = "cxs_plan_${key.planId}",
            creationCallback = { factory -> factory.create(key) },
        )
        PlanRunnerScreen(
            viewModel = viewModel,
            onOpenWorkReview = { taskId -> onNavigate(ChaoxingStudyNavKey.WorkReview(taskId)) },
            onBack = onBack,
        )
    }

    entry<ChaoxingStudyNavKey.WorkReview> { key ->
        val viewModel = hiltViewModel<WorkReviewViewModel, WorkReviewViewModel.Factory>(
            key = "cxs_review_${key.taskId}",
            creationCallback = { factory -> factory.create(key) },
        )
        WorkReviewScreen(viewModel = viewModel, onBack = onBack)
    }

    entry<ChaoxingStudyNavKey.TikuModels> {
        val viewModel: TikuModelsViewModel = hiltViewModel()
        TikuModelsScreen(viewModel = viewModel, onBack = onBack)
    }

    entry<ChaoxingStudyNavKey.CacheAndUsage> {
        val viewModel: CacheAndUsageViewModel = hiltViewModel()
        CacheAndUsageScreen(viewModel = viewModel, onBack = onBack)
    }
}
