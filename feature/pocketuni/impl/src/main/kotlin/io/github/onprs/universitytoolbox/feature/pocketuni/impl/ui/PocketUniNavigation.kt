package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui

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
import io.github.onprs.universitytoolbox.feature.pocketuni.api.PocketUniNavKey
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.PocketUniAccountsScreen
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.PocketUniActivityDetailScreen
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.PocketUniGrabConfigScreen
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.PocketUniHomeScreen
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniAccountsViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniActivityDetailViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabConfigViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeViewModel
import kotlinx.serialization.json.Json

/**
 * 第二课堂模块自包含 Navigation 3 子路由容器。
 */
@Composable
fun PocketUniRootFlow(initialRoute: PocketUniNavKey = PocketUniNavKey.Home, onExitToHost: () -> Unit) {
    PocketUniSubNavigationContainer(
        initialRoute = initialRoute,
        onExitToHost = onExitToHost,
    ) { onNavigate, onBack ->
        registerPocketUniSubEntries(onNavigate = onNavigate, onBack = onBack)
    }
}

@Composable
internal fun PocketUniSubNavigationContainer(
    initialRoute: PocketUniNavKey,
    onExitToHost: () -> Unit,
    registerEntries: EntryProviderScope<NavKey>.(
        onNavigate: (PocketUniNavKey) -> Unit,
        onBack: () -> Unit,
    ) -> Unit,
) {
    val currentOnExitToHost by rememberUpdatedState(onExitToHost)
    val subBackStack = rememberSaveable(initialRoute, saver = pocketUniSubBackStackSaver()) {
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
                { target -> subBackStack.pushPocketUniRoute(target) },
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

internal fun SnapshotStateList<NavKey>.pushPocketUniRoute(target: PocketUniNavKey) {
    if (lastOrNull() == target) return
    add(target)
}

internal fun pocketUniSubBackStackSaver(): Saver<SnapshotStateList<NavKey>, ArrayList<String>> = Saver(
    save = { stateList ->
        val encoded = ArrayList<String>(stateList.size)
        for (entry in stateList) {
            if (entry is PocketUniNavKey) {
                encoded.add(Json.encodeToString(PocketUniNavKey.serializer(), entry))
            }
        }
        encoded
    },
    restore = { savedList ->
        val decoded = savedList.mapNotNull { raw ->
            runCatching { Json.decodeFromString(PocketUniNavKey.serializer(), raw) }.getOrNull()
        }
        if (decoded.isEmpty()) null else mutableStateListOf<NavKey>().apply { addAll(decoded) }
    },
)

/**
 * 向宿主 `EntryProviderScope<NavKey>` 注册第二课堂全部路由入口。
 */
fun EntryProviderScope<NavKey>.installPocketUniEntries() {
    entry<PocketUniNavKey.Home> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        PocketUniRootFlow(
            initialRoute = PocketUniNavKey.Home,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<PocketUniNavKey.Accounts> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        PocketUniRootFlow(
            initialRoute = PocketUniNavKey.Accounts,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<PocketUniNavKey.ActivityDetail> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        PocketUniRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<PocketUniNavKey.GrabConfig> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        PocketUniRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
}

private fun EntryProviderScope<NavKey>.registerPocketUniSubEntries(
    onNavigate: (PocketUniNavKey) -> Unit,
    onBack: () -> Unit,
) {
    entry<PocketUniNavKey.Home> {
        val viewModel: PocketUniHomeViewModel = hiltViewModel()
        PocketUniHomeScreen(viewModel = viewModel, onNavigate = onNavigate, onBack = onBack)
    }
    entry<PocketUniNavKey.Accounts> {
        val viewModel: PocketUniAccountsViewModel = hiltViewModel()
        PocketUniAccountsScreen(viewModel = viewModel, onBack = onBack)
    }
    entry<PocketUniNavKey.ActivityDetail> { key ->
        val viewModel = hiltViewModel<PocketUniActivityDetailViewModel, PocketUniActivityDetailViewModel.Factory>(
            key = "pu_detail_${key.accountId}_${key.activityId}",
            creationCallback = { factory -> factory.create(key) },
        )
        PocketUniActivityDetailScreen(
            viewModel = viewModel,
            onScheduleGrab = { id, title ->
                onNavigate(
                    PocketUniNavKey.GrabConfig(
                        accountId = key.accountId,
                        initialActivityId = id,
                        initialActivityTitle = title,
                    ),
                )
            },
            onBack = onBack,
        )
    }
    entry<PocketUniNavKey.GrabConfig> { key ->
        val viewModel = hiltViewModel<PocketUniGrabConfigViewModel, PocketUniGrabConfigViewModel.Factory>(
            key = "pu_grab_cfg_${key.accountId}_${key.initialActivityId ?: 0L}",
            creationCallback = { factory -> factory.create(key) },
        )
        PocketUniGrabConfigScreen(viewModel = viewModel, onBack = onBack)
    }
}
