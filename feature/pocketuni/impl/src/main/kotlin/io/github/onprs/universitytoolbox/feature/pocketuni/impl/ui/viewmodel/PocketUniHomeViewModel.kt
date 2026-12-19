package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListItemDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListQueryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditActivityHistoryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditActivityRecordDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditApplyHistoryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditModulesDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditOverviewDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMyActivityDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMyActivityListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuUserHomeStatsDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccessGuard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniCreditRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

enum class PocketUniHomeTab {
    ACTIVITIES,
    MINE,
    CREDITS,
    GRAB,
}

enum class PocketUniMineCategory {
    JOINED,
    COLLECTED,
    SIGN_IN_TODO,
    SIGN_OUT_TODO,
    CAN_SIGN,
}

enum class PocketUniCreditSubTab {
    ACTIVITY,
    APPLY,
}

internal val SUPPORTED_ACTIVITY_FILTER_KEYS: Set<String> = setOf(
    "categorys",
    "subCategoryId",
    "cids",
    "oids",
    "allowYears",
    "tids",
)

data class PocketUniHomeUiState(
    val isAllowed: Boolean = true,
    val selectedTab: PocketUniHomeTab = PocketUniHomeTab.ACTIVITIES,
    val accounts: List<PocketUniAccountEntity> = emptyList(),
    val selectedAccount: PocketUniAccountEntity? = null,
    // 活动广场状态（严格对齐上游协议：status 0=全部/1=未开始/2=进行中/3=已结束，sort 0=综合/1=即将开始/2=最热）
    val searchKeyword: String = "",
    val statusFilter: Int = 0,
    val sortOption: Int = 0,
    val filterGroups: List<PuActivityFilterGroupDto> = emptyList(),
    val selectedFilters: Map<String, Long> = emptyMap(),
    val activities: List<PuActivityListItemDto> = emptyList(),
    val activityPage: Int = 1,
    val activityTotalPages: Int = 1,
    val isLoadingActivities: Boolean = false,
    val activitiesError: PocketUniUiText? = null,
    val isActivitiesPaginationError: Boolean = false,
    // 我的活动与待办状态
    val mineCategory: PocketUniMineCategory = PocketUniMineCategory.JOINED,
    val myActivities: List<PuMyActivityDto> = emptyList(),
    val mineGenericItems: List<PuActivityListItemDto> = emptyList(),
    val minePage: Int = 1,
    val mineTotalPages: Int = 1,
    val isLoadingMine: Boolean = false,
    val mineError: PocketUniUiText? = null,
    val isMinePaginationError: Boolean = false,
    // 学分中心状态
    val creditSubTab: PocketUniCreditSubTab = PocketUniCreditSubTab.ACTIVITY,
    val homeStats: PuUserHomeStatsDto? = null,
    val creditOverview: PuCreditOverviewDto? = null,
    val activityCreditModules: PuCreditModulesDto? = null,
    val applyCreditModules: PuCreditModulesDto? = null,
    val creditActivities: List<PuCreditActivityRecordDto> = emptyList(),
    val creditActivityPage: Int = 1,
    val creditActivityTotalPages: Int = 1,
    val creditApplies: List<JsonObject> = emptyList(),
    val creditApplyPage: Int = 1,
    val creditApplyTotalPages: Int = 1,
    val isLoadingCredits: Boolean = false,
    val isLoadingMoreCredits: Boolean = false,
    val creditsError: PocketUniUiText? = null,
    // 自动抢活动状态
    val grabTasks: List<PocketUniGrabTaskEntity> = emptyList(),
    val inspectingTaskId: String? = null,
    val inspectingEvents: List<PocketUniGrabEventEntity> = emptyList(),
    val isCalibratingClock: Boolean = false,
    val statusMessage: PocketUniUiText? = null,
) {
    val hasMoreActivities: Boolean
        get() = activityPage < activityTotalPages

    val hasMoreMine: Boolean
        get() = mineCategory != PocketUniMineCategory.CAN_SIGN && minePage < mineTotalPages

    val hasMoreCreditActivities: Boolean
        get() = creditActivityPage < creditActivityTotalPages

    val hasMoreCreditApplies: Boolean
        get() = creditApplyPage < creditApplyTotalPages

    val supportedFilterGroups: List<PuActivityFilterGroupDto>
        get() = filterGroups.filter { group ->
            group.key in SUPPORTED_ACTIVITY_FILTER_KEYS &&
                group.infoList.any { opt -> opt.effectiveIdForGroup(group.key) > 0L }
        }
}

@HiltViewModel
class PocketUniHomeViewModel @Inject constructor(
    private val accessGuard: PocketUniAccessGuard,
    private val accountRepository: PocketUniAccountRepository,
    private val activityRepository: PocketUniActivityRepository,
    private val creditRepository: PocketUniCreditRepository,
    private val grabCoordinator: PocketUniGrabCoordinator,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(PocketUniHomeUiState(isAllowed = accessGuard.isAllowed()))
    val uiState: StateFlow<PocketUniHomeUiState> = mutableUiState.asStateFlow()

    private var grabTasksJob: Job? = null
    private var inspectEventsJob: Job? = null
    private var activitiesJob: Job? = null
    private var filtersJob: Job? = null
    private var mineJob: Job? = null
    private var creditsJob: Job? = null
    private var creditLoadMoreJob: Job? = null
    private var lastAccountId: String? = null

    init {
        viewModelScope.launch {
            accessGuard.observeAllowed().collectLatest { allowed ->
                mutableUiState.update { it.copy(isAllowed = allowed) }
            }
        }
        viewModelScope.launch {
            accountRepository.observeAccounts().collectLatest { list ->
                val selected = list.firstOrNull { it.isSelected } ?: list.firstOrNull()
                mutableUiState.update { it.copy(accounts = list, selectedAccount = selected) }
                if (selected?.id != lastAccountId) {
                    lastAccountId = selected?.id
                    onActiveAccountChanged(selected)
                }
            }
        }
    }

    fun selectTab(tab: PocketUniHomeTab) {
        mutableUiState.update { it.copy(selectedTab = tab) }
        val accountId = mutableUiState.value.selectedAccount?.id ?: return
        when (tab) {
            PocketUniHomeTab.ACTIVITIES -> if (mutableUiState.value.activities.isEmpty()) {
                refreshActivities(resetPage = true)
            }
            PocketUniHomeTab.MINE -> loadMineCategory(accountId, mutableUiState.value.mineCategory, resetPage = true)
            PocketUniHomeTab.CREDITS -> if (mutableUiState.value.creditOverview == null) {
                refreshCredits()
            }
            PocketUniHomeTab.GRAB -> Unit
        }
    }

    fun selectAccount(accountId: String) {
        viewModelScope.launch {
            accountRepository.selectAccount(accountId)
        }
    }

    fun updateSearchKeyword(keyword: String) {
        mutableUiState.update { it.copy(searchKeyword = keyword) }
    }

    fun updateActivityFilters(
        status: Int = mutableUiState.value.statusFilter,
        sort: Int = mutableUiState.value.sortOption,
        selectedFilters: Map<String, Long> = mutableUiState.value.selectedFilters,
    ) {
        mutableUiState.update {
            it.copy(
                statusFilter = status,
                sortOption = sort,
                selectedFilters = selectedFilters,
            )
        }
        refreshActivities(resetPage = true)
    }

    fun refreshCurrentTab() {
        when (mutableUiState.value.selectedTab) {
            PocketUniHomeTab.ACTIVITIES -> refreshActivities(resetPage = true)
            PocketUniHomeTab.MINE -> mutableUiState.value.selectedAccount?.let {
                loadMineCategory(it.id, mutableUiState.value.mineCategory, resetPage = true)
            }
            PocketUniHomeTab.CREDITS -> refreshCredits()
            PocketUniHomeTab.GRAB -> Unit
        }
    }

    fun refreshActivities(resetPage: Boolean = true) {
        val snapshot = mutableUiState.value
        val accountId = snapshot.selectedAccount?.id ?: return
        if (!resetPage && (snapshot.isLoadingActivities || !snapshot.hasMoreActivities)) return
        val nextPage = if (resetPage) 1 else snapshot.activityPage + 1
        activitiesJob?.cancel()
        activitiesJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    isLoadingActivities = true,
                    activitiesError = null,
                    isActivitiesPaginationError = false,
                )
            }
            val query = buildActivityQuery(mutableUiState.value, nextPage)
            when (val res = activityRepository.listActivities(accountId, query)) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.selectedAccount?.id != accountId) return@update cur
                    val merged = (if (resetPage) res.data.list else cur.activities + res.data.list)
                        .distinctBy { it.id }
                    cur.copy(
                        activities = merged,
                        activityPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                        activityTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                        isLoadingActivities = false,
                        activitiesError = null,
                        isActivitiesPaginationError = false,
                    )
                }
                is AppResult.Failure -> mutableUiState.update { cur ->
                    if (cur.selectedAccount?.id != accountId) return@update cur
                    val errText = res.error.toUiText()
                    cur.copy(
                        isLoadingActivities = false,
                        activitiesError = errText,
                        isActivitiesPaginationError = !resetPage,
                        statusMessage = if (cur.activities.isNotEmpty()) errText else cur.statusMessage,
                    )
                }
            }
        }
    }

    fun selectMineCategory(category: PocketUniMineCategory) {
        mutableUiState.update {
            it.copy(
                mineCategory = category,
                myActivities = emptyList(),
                mineGenericItems = emptyList(),
                minePage = 1,
                mineTotalPages = 1,
                mineError = null,
                isMinePaginationError = false,
            )
        }
        val accountId = mutableUiState.value.selectedAccount?.id ?: return
        loadMineCategory(accountId, category, resetPage = true)
    }

    fun loadMoreMine() {
        val state = mutableUiState.value
        val accountId = state.selectedAccount?.id ?: return
        if (!state.hasMoreMine || state.isLoadingMine) return
        loadMineCategory(accountId, state.mineCategory, resetPage = false)
    }

    fun selectCreditSubTab(subTab: PocketUniCreditSubTab) {
        mutableUiState.update { it.copy(creditSubTab = subTab) }
    }

    fun refreshCredits() {
        val accountId = mutableUiState.value.selectedAccount?.id ?: return
        creditsJob?.cancel()
        creditLoadMoreJob?.cancel()
        creditsJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    isLoadingCredits = true,
                    isLoadingMoreCredits = false,
                    creditsError = null,
                )
            }
            val overviewDeferred = async { creditRepository.getCreditOverview(accountId) }
            val statsDeferred = async { creditRepository.getHomeStats(accountId) }
            val actModDeferred = async { creditRepository.getActivityModules(accountId) }
            val applyModDeferred = async { creditRepository.getApplyModules(accountId) }
            val actHistDeferred = async { creditRepository.listCreditActivities(accountId, page = 1) }
            val applyHistDeferred = async { creditRepository.listCreditApplies(accountId, page = 1) }

            val overview = overviewDeferred.await()
            val stats = statsDeferred.await()
            val actMods = actModDeferred.await()
            val applyMods = applyModDeferred.await()
            val actHist = actHistDeferred.await()
            val applyHist = applyHistDeferred.await()

            val firstFailure = listOf(overview, actMods, actHist)
                .filterIsInstance<AppResult.Failure>()
                .firstOrNull()
            mutableUiState.update { cur ->
                if (cur.selectedAccount?.id != accountId) return@update cur
                val actPageInfo = (actHist as? AppResult.Success)?.data?.pageInfo
                val applyPageInfo = (applyHist as? AppResult.Success)?.data?.pageInfo
                cur.copy(
                    homeStats = (stats as? AppResult.Success)?.data ?: cur.homeStats,
                    creditOverview = (overview as? AppResult.Success)?.data ?: cur.creditOverview,
                    activityCreditModules = (actMods as? AppResult.Success)?.data ?: cur.activityCreditModules,
                    applyCreditModules = (applyMods as? AppResult.Success)?.data ?: cur.applyCreditModules,
                    creditActivities = (actHist as? AppResult.Success)?.data?.list ?: cur.creditActivities,
                    creditActivityPage = actPageInfo?.page?.coerceAtLeast(1) ?: cur.creditActivityPage,
                    creditActivityTotalPages = actPageInfo?.total?.coerceAtLeast(1) ?: cur.creditActivityTotalPages,
                    creditApplies = (applyHist as? AppResult.Success)?.data?.list ?: cur.creditApplies,
                    creditApplyPage = applyPageInfo?.page?.coerceAtLeast(1) ?: cur.creditApplyPage,
                    creditApplyTotalPages = applyPageInfo?.total?.coerceAtLeast(1) ?: cur.creditApplyTotalPages,
                    isLoadingCredits = false,
                    creditsError = if (overview is AppResult.Failure) firstFailure?.error?.toUiText() else null,
                )
            }
        }
    }

    fun loadMoreCreditRecords() {
        val state = mutableUiState.value
        val accountId = state.selectedAccount?.id ?: return
        if (state.isLoadingMoreCredits || state.isLoadingCredits) return
        val subTab = state.creditSubTab
        val canLoad = if (subTab == PocketUniCreditSubTab.ACTIVITY) {
            state.hasMoreCreditActivities
        } else {
            state.hasMoreCreditApplies
        }
        if (!canLoad) return
        creditLoadMoreJob?.cancel()
        creditLoadMoreJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingMoreCredits = true) }
            if (subTab == PocketUniCreditSubTab.ACTIVITY) {
                val nextPage = state.creditActivityPage + 1
                val res = creditRepository.listCreditActivities(accountId, page = nextPage)
                mutableUiState.update { cur -> reduceCreditActivityPage(cur, accountId, nextPage, res) }
            } else {
                val nextPage = state.creditApplyPage + 1
                val res = creditRepository.listCreditApplies(accountId, page = nextPage)
                mutableUiState.update { cur -> reduceCreditApplyPage(cur, accountId, nextPage, res) }
            }
        }
    }

    fun calibrateClock() {
        val accountId = mutableUiState.value.selectedAccount?.id ?: return
        viewModelScope.launch {
            mutableUiState.update { it.copy(isCalibratingClock = true) }
            when (val res = accountRepository.calibrateClock(accountId)) {
                is AppResult.Success -> mutableUiState.update {
                    it.copy(
                        isCalibratingClock = false,
                        statusMessage = PocketUniUiText.Resource(
                            R.string.pocketuni_msg_clock_calibrated,
                            listOf(res.data),
                        ),
                    )
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isCalibratingClock = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun stopGrabTask(taskId: String) {
        viewModelScope.launch {
            when (val res = grabCoordinator.stopTask(taskId)) {
                is AppResult.Success -> mutableUiState.update {
                    it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_msg_grab_stopped))
                }
                is AppResult.Failure -> mutableUiState.update { it.copy(statusMessage = res.error.toUiText()) }
            }
        }
    }

    fun deleteGrabTask(taskId: String) {
        viewModelScope.launch {
            grabCoordinator.deleteTask(taskId)
        }
    }

    fun clearFinishedGrabTasks() {
        viewModelScope.launch {
            grabCoordinator.clearFinishedTasks()
        }
    }

    fun inspectTaskEvents(taskId: String?) {
        inspectEventsJob?.cancel()
        mutableUiState.update { it.copy(inspectingTaskId = taskId, inspectingEvents = emptyList()) }
        if (taskId == null) return
        inspectEventsJob = viewModelScope.launch {
            grabCoordinator.observeTaskEvents(taskId).collectLatest { events ->
                mutableUiState.update { it.copy(inspectingEvents = events) }
            }
        }
    }

    fun clearMessage() {
        mutableUiState.update { it.copy(statusMessage = null) }
    }

    private fun onActiveAccountChanged(account: PocketUniAccountEntity?) {
        grabTasksJob?.cancel()
        inspectEventsJob?.cancel()
        activitiesJob?.cancel()
        filtersJob?.cancel()
        mineJob?.cancel()
        creditsJob?.cancel()
        creditLoadMoreJob?.cancel()
        mutableUiState.update { resetStateForAccountSwitch(it) }
        if (account == null) return
        val accountId = account.id
        grabTasksJob = viewModelScope.launch {
            grabCoordinator.observeTasks(accountId).collectLatest { tasks ->
                mutableUiState.update { cur ->
                    if (cur.selectedAccount?.id == accountId) cur.copy(grabTasks = tasks) else cur
                }
            }
        }
        filtersJob = viewModelScope.launch {
            when (val filters = activityRepository.getActivityFilters(accountId)) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.selectedAccount?.id == accountId) cur.copy(filterGroups = filters.data) else cur
                }
                is AppResult.Failure -> Unit
            }
        }
        refreshCurrentTab()
    }

    private fun loadMineCategory(accountId: String, category: PocketUniMineCategory, resetPage: Boolean) {
        val nextPage = if (resetPage) 1 else mutableUiState.value.minePage + 1
        mineJob?.cancel()
        mineJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingMine = true, mineError = null, isMinePaginationError = false) }
            when (category) {
                PocketUniMineCategory.JOINED -> {
                    val res = activityRepository.listMyActivities(accountId, page = nextPage)
                    mutableUiState.update { cur -> reduceMineJoinedResult(cur, accountId, resetPage, nextPage, res) }
                }
                PocketUniMineCategory.CAN_SIGN -> {
                    val res = activityRepository.listCanSignActivities(accountId)
                    mutableUiState.update { cur -> reduceMineCanSignResult(cur, accountId, res) }
                }
                PocketUniMineCategory.COLLECTED,
                PocketUniMineCategory.SIGN_IN_TODO,
                PocketUniMineCategory.SIGN_OUT_TODO,
                -> {
                    val res = fetchPagedMineCategory(accountId, category, nextPage)
                    mutableUiState.update { cur ->
                        reduceMinePagedResult(cur, accountId, category, resetPage, nextPage, res)
                    }
                }
            }
        }
    }

    private suspend fun fetchPagedMineCategory(
        accountId: String,
        category: PocketUniMineCategory,
        page: Int,
    ): AppResult<PuActivityListResultDto> = when (category) {
        PocketUniMineCategory.COLLECTED -> activityRepository.listCollectedActivities(accountId, page = page)
        PocketUniMineCategory.SIGN_IN_TODO -> activityRepository.listSignInTodo(accountId, page = page)
        PocketUniMineCategory.SIGN_OUT_TODO -> activityRepository.listSignOutTodo(accountId, page = page)
        PocketUniMineCategory.JOINED, PocketUniMineCategory.CAN_SIGN -> AppResult.Success(PuActivityListResultDto())
    }
}

private fun reduceCreditActivityPage(
    cur: PocketUniHomeUiState,
    accountId: String,
    nextPage: Int,
    res: AppResult<PuCreditActivityHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditActivities = mergeCreditActivities(cur.creditActivities, res.data.list),
            creditActivityPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
            creditActivityTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingMoreCredits = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingMoreCredits = false, statusMessage = res.error.toUiText())
    }
}

private fun reduceCreditApplyPage(
    cur: PocketUniHomeUiState,
    accountId: String,
    nextPage: Int,
    res: AppResult<PuCreditApplyHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditApplies = cur.creditApplies + res.data.list,
            creditApplyPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
            creditApplyTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingMoreCredits = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingMoreCredits = false, statusMessage = res.error.toUiText())
    }
}

private fun reduceMineJoinedResult(
    cur: PocketUniHomeUiState,
    accountId: String,
    resetPage: Boolean,
    nextPage: Int,
    res: AppResult<PuMyActivityListResultDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.mineCategory != PocketUniMineCategory.JOINED) return cur
    return when (res) {
        is AppResult.Success -> {
            val merged = (if (resetPage) res.data.list else cur.myActivities + res.data.list).distinctBy { it.id }
            cur.copy(
                myActivities = merged,
                minePage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                mineTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                isLoadingMine = false,
                mineError = null,
                isMinePaginationError = false,
            )
        }
        is AppResult.Failure -> reduceMineFailure(cur, resetPage, cur.myActivities.isNotEmpty(), res.error.toUiText())
    }
}

private fun reduceMineCanSignResult(
    cur: PocketUniHomeUiState,
    accountId: String,
    res: AppResult<List<PuActivityListItemDto>>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.mineCategory != PocketUniMineCategory.CAN_SIGN) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            mineGenericItems = res.data.distinctBy { it.id },
            minePage = 1,
            mineTotalPages = 1,
            isLoadingMine = false,
            mineError = null,
            isMinePaginationError = false,
        )
        is AppResult.Failure -> reduceMineFailure(
            cur,
            resetPage = true,
            hasExisting = cur.mineGenericItems.isNotEmpty(),
            res.error.toUiText(),
        )
    }
}

private fun reduceMinePagedResult(
    cur: PocketUniHomeUiState,
    accountId: String,
    category: PocketUniMineCategory,
    resetPage: Boolean,
    nextPage: Int,
    res: AppResult<PuActivityListResultDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.mineCategory != category) return cur
    return when (res) {
        is AppResult.Success -> {
            val merged = (if (resetPage) res.data.list else cur.mineGenericItems + res.data.list).distinctBy { it.id }
            cur.copy(
                mineGenericItems = merged,
                minePage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                mineTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                isLoadingMine = false,
                mineError = null,
                isMinePaginationError = false,
            )
        }
        is AppResult.Failure -> reduceMineFailure(
            cur,
            resetPage,
            cur.mineGenericItems.isNotEmpty(),
            res.error.toUiText(),
        )
    }
}

private fun reduceMineFailure(
    cur: PocketUniHomeUiState,
    resetPage: Boolean,
    hasExisting: Boolean,
    errorText: PocketUniUiText,
): PocketUniHomeUiState = cur.copy(
    isLoadingMine = false,
    mineError = errorText,
    isMinePaginationError = !resetPage,
    statusMessage = if (hasExisting) errorText else cur.statusMessage,
)

private fun buildActivityQuery(state: PocketUniHomeUiState, page: Int): PuActivityListQueryDto = PuActivityListQueryDto(
    page = page,
    limit = PocketUniActivityRepository.DEFAULT_PAGE_LIMIT,
    sort = state.sortOption,
    title = state.searchKeyword.trim(),
    status = state.statusFilter,
    categorys = state.selectedFilters["categorys"]?.let(::listOf).orEmpty(),
    subCategoryId = state.selectedFilters["subCategoryId"]?.let(::listOf).orEmpty(),
    cids = state.selectedFilters["cids"]?.let(::listOf).orEmpty(),
    oids = state.selectedFilters["oids"]?.let(::listOf).orEmpty(),
    allowYears = state.selectedFilters["allowYears"]?.let(::listOf).orEmpty(),
    tids = state.selectedFilters["tids"]?.let(::listOf).orEmpty(),
)

private fun resetStateForAccountSwitch(state: PocketUniHomeUiState): PocketUniHomeUiState = state.copy(
    activities = emptyList(),
    activityPage = 1,
    activityTotalPages = 1,
    isLoadingActivities = false,
    filterGroups = emptyList(),
    selectedFilters = emptyMap(),
    myActivities = emptyList(),
    mineGenericItems = emptyList(),
    minePage = 1,
    mineTotalPages = 1,
    isLoadingMine = false,
    homeStats = null,
    creditOverview = null,
    activityCreditModules = null,
    applyCreditModules = null,
    creditActivities = emptyList(),
    creditActivityPage = 1,
    creditActivityTotalPages = 1,
    creditApplies = emptyList(),
    creditApplyPage = 1,
    creditApplyTotalPages = 1,
    isLoadingCredits = false,
    isLoadingMoreCredits = false,
    grabTasks = emptyList(),
    inspectingTaskId = null,
    inspectingEvents = emptyList(),
    activitiesError = null,
    isActivitiesPaginationError = false,
    mineError = null,
    isMinePaginationError = false,
    creditsError = null,
)

private fun mergeCreditActivities(
    existing: List<PuCreditActivityRecordDto>,
    incoming: List<PuCreditActivityRecordDto>,
): List<PuCreditActivityRecordDto> = (existing + incoming).distinctBy {
    if (it.id > 0L) "${it.id}_${it.finishAt}" else "${it.name}_${it.startTime}_${it.finishAt}"
}
