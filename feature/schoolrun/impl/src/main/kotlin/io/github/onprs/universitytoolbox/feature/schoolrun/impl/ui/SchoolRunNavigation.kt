package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui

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
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SchoolRunNavKey
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen.SchoolRunAccountsScreen
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen.SchoolRunHomeScreen
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen.SchoolRunRecordDetailScreen
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunAccountsViewModel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeViewModel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunRecordDetailViewModel
import kotlinx.serialization.json.Json

/**
 * 模拟校园跑模块自包含 Navigation 3 子路由容器。
 */
@Composable
fun SchoolRunRootFlow(initialRoute: SchoolRunNavKey = SchoolRunNavKey.Home, onExitToHost: () -> Unit) {
    SchoolRunSubNavigationContainer(
        initialRoute = initialRoute,
        onExitToHost = onExitToHost,
    ) { onNavigate, onBack ->
        registerSchoolRunSubEntries(onNavigate = onNavigate, onBack = onBack)
    }
}

@Composable
internal fun SchoolRunSubNavigationContainer(
    initialRoute: SchoolRunNavKey,
    onExitToHost: () -> Unit,
    registerEntries: EntryProviderScope<NavKey>.(
        onNavigate: (SchoolRunNavKey) -> Unit,
        onBack: () -> Unit,
    ) -> Unit,
) {
    val currentOnExitToHost by rememberUpdatedState(onExitToHost)
    val subBackStack = rememberSaveable(initialRoute, saver = schoolRunSubBackStackSaver()) {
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
                { target -> subBackStack.pushSchoolRunRoute(target) },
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

internal fun SnapshotStateList<NavKey>.pushSchoolRunRoute(target: SchoolRunNavKey) {
    if (lastOrNull() == target) return
    add(target)
}

internal fun schoolRunSubBackStackSaver(): Saver<SnapshotStateList<NavKey>, ArrayList<String>> = Saver(
    save = { stateList ->
        val encoded = ArrayList<String>(stateList.size)
        for (entry in stateList) {
            if (entry is SchoolRunNavKey) {
                encoded.add(Json.encodeToString(SchoolRunNavKey.serializer(), entry))
            }
        }
        encoded
    },
    restore = { savedList ->
        val decoded = savedList.mapNotNull { raw ->
            runCatching { Json.decodeFromString(SchoolRunNavKey.serializer(), raw) }.getOrNull()
        }
        if (decoded.isEmpty()) null else mutableStateListOf<NavKey>().apply { addAll(decoded) }
    },
)

/**
 * 向宿主 `EntryProviderScope<NavKey>` 注册模拟校园跑全部路由入口。
 */
fun EntryProviderScope<NavKey>.installSchoolRunEntries() {
    entry<SchoolRunNavKey.Home> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        SchoolRunRootFlow(
            initialRoute = SchoolRunNavKey.Home,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<SchoolRunNavKey.Accounts> {
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        SchoolRunRootFlow(
            initialRoute = SchoolRunNavKey.Accounts,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
    entry<SchoolRunNavKey.RecordDetail> { key ->
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        SchoolRunRootFlow(
            initialRoute = key,
            onExitToHost = { backDispatcher?.onBackPressed() },
        )
    }
}

private fun EntryProviderScope<NavKey>.registerSchoolRunSubEntries(
    onNavigate: (SchoolRunNavKey) -> Unit,
    onBack: () -> Unit,
) {
    entry<SchoolRunNavKey.Home> {
        val viewModel: SchoolRunHomeViewModel = hiltViewModel()
        SchoolRunHomeScreen(viewModel = viewModel, onNavigate = onNavigate, onBack = onBack)
    }
    entry<SchoolRunNavKey.Accounts> {
        val viewModel: SchoolRunAccountsViewModel = hiltViewModel()
        SchoolRunAccountsScreen(viewModel = viewModel, onBack = onBack)
    }
    entry<SchoolRunNavKey.RecordDetail> { key ->
        val viewModel = hiltViewModel<SchoolRunRecordDetailViewModel, SchoolRunRecordDetailViewModel.Factory>(
            key = "sr_detail_${key.accountId}_${key.recordId}",
            creationCallback = { factory -> factory.create(key) },
        )
        SchoolRunRecordDetailScreen(viewModel = viewModel, onBack = onBack)
    }
}
