package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterOptionDto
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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityCategoryInfo
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniCreditRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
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

internal const val CATEGORY_FILTER_KEY = "categorys"
internal const val SUB_CATEGORY_FILTER_KEY = "subCategoryId"

internal val SUPPORTED_ACTIVITY_FILTER_KEYS: Set<String> = setOf(
    CATEGORY_FILTER_KEY,
    SUB_CATEGORY_FILTER_KEY,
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
    val creditUnit: String = "",
    val activityCategories: Map<Long, PocketUniActivityCategoryInfo> = emptyMap(),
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
    val selectedActivityCreditModuleName: String? = null,
    val selectedActivityCreditModuleIds: List<Long> = emptyList(),
    val creditApplies: List<JsonObject> = emptyList(),
    val creditApplyPage: Int = 1,
    val creditApplyTotalPages: Int = 1,
    val selectedApplyCreditModuleName: String? = null,
    val selectedApplyCreditModuleIds: List<Long> = emptyList(),
    val isLoadingCredits: Boolean = false,
    val isLoadingCreditActivities: Boolean = false,
    val isLoadingMoreCreditActivities: Boolean = false,
    val isLoadingCreditApplies: Boolean = false,
    val isLoadingMoreCreditApplies: Boolean = false,
    val creditsError: PocketUniUiText? = null,
    // 自动抢活动状态
    val grabTasks: List<PocketUniGrabTaskEntity> = emptyList(),
    val inspectingTaskId: String? = null,
    val inspectingEvents: List<PocketUniGrabEventEntity> = emptyList(),
    val statusMessage: PocketUniUiText? = null,
) {
    val isLoadingCreditRecords: Boolean
        get() = if (creditSubTab == PocketUniCreditSubTab.ACTIVITY) {
            isLoadingCreditActivities
        } else {
            isLoadingCreditApplies
        }

    val isLoadingMoreCredits: Boolean
        get() = if (creditSubTab == PocketUniCreditSubTab.ACTIVITY) {
            isLoadingMoreCreditActivities
        } else {
            isLoadingMoreCreditApplies
        }

    val hasMoreActivities: Boolean
        get() = activityPage < activityTotalPages

    val hasMoreMine: Boolean
        get() = mineCategory != PocketUniMineCategory.CAN_SIGN && minePage < mineTotalPages

    val hasMoreCreditActivities: Boolean
        get() = creditActivityPage < creditActivityTotalPages

    val hasMoreCreditApplies: Boolean
        get() = creditApplyPage < creditApplyTotalPages

    val supportedFilterGroups: List<PuActivityFilterGroupDto>
        get() = filterGroups.mapNotNull { group ->
            if (group.key !in SUPPORTED_ACTIVITY_FILTER_KEYS) return@mapNotNull null
            val validOptions = group.infoList
                .filter { opt -> opt.effectiveIdForGroup(group.key) > 0L && opt.name.isNotBlank() }
                .distinctBy { opt -> opt.effectiveIdForGroup(group.key) }
            if (validOptions.isEmpty()) null else group.copy(infoList = validOptions)
        }

    val creditCategoryOptions: List<PuActivityFilterOptionDto>
        get() = filterGroups
            .firstOrNull { it.key == CATEGORY_FILTER_KEY }
            ?.infoList
            ?.filter { it.effectiveIdForGroup(CATEGORY_FILTER_KEY) > 0L && it.name.isNotBlank() }
            ?.distinctBy { it.effectiveIdForGroup(CATEGORY_FILTER_KEY) }
            .orEmpty()

    val subCategoryOptions: List<PuActivityFilterOptionDto>
        get() {
            val selectedCategoryId = selectedFilters[CATEGORY_FILTER_KEY] ?: return emptyList()
            val selectedCategory = creditCategoryOptions.firstOrNull {
                it.effectiveIdForGroup(CATEGORY_FILTER_KEY) == selectedCategoryId
            } ?: return emptyList()
            return selectedCategory.infoList
                .filter { it.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY) > 0L && it.name.isNotBlank() }
                .distinctBy { it.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY) }
        }

    val creditCategoryOrder: List<String>
        get() = creditCategoryOptions.map { it.name.trim() }
            .ifEmpty { activityCreditModules?.list?.map { it.name.trim() }.orEmpty() }

    val moreFilterGroups: List<PuActivityFilterGroupDto>
        get() {
            val hideSubGroup = subCategoryOptions.isNotEmpty() ||
                creditCategoryOptions.any { opt ->
                    opt.infoList.any { child -> child.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY) > 0L }
                }
            return supportedFilterGroups.filter { group ->
                group.key != CATEGORY_FILTER_KEY && (!hideSubGroup || group.key != SUB_CATEGORY_FILTER_KEY)
            }
        }

    val activeMoreFilterCount: Int
        get() {
            val moreKeys = moreFilterGroups.mapTo(HashSet()) { it.key }
            return selectedFilters.keys.count { it in moreKeys }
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
    private var categoryObserveJob: Job? = null
    private var creditUnitJob: Job? = null
    private var activitiesJob: Job? = null
    private val activityEnrichJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
    private var filtersJob: Job? = null
    private var mineJob: Job? = null
    private val mineEnrichJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
    private var creditsJob: Job? = null
    private var creditActivityRecordsJob: Job? = null
    private var creditApplyRecordsJob: Job? = null
    private val creditEnrichJobs: MutableSet<Job> = ConcurrentHashMap.newKeySet()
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
        if (resetPage) {
            cancelEnrichJobs(activityEnrichJobs)
        }
        activitiesJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    isLoadingActivities = true,
                    activitiesError = null,
                    isActivitiesPaginationError = false,
                )
            }
            val currentState = mutableUiState.value
            val query = buildActivityQuery(currentState, nextPage)
            when (val res = activityRepository.listActivities(accountId, query)) {
                is AppResult.Success -> {
                    mutableUiState.update { cur ->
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
                    syncLoadedActivitiesCategories(
                        accountId = accountId,
                        selectedFilters = currentState.selectedFilters,
                        activityIds = res.data.list.map { it.id },
                        replaceRunningEnrich = resetPage,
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

    fun selectCreditModuleFilter(moduleName: String?, moduleIds: List<Long>) {
        val state = mutableUiState.value
        val accountId = state.selectedAccount?.id ?: return
        val subTab = state.creditSubTab
        val currentName = if (subTab == PocketUniCreditSubTab.ACTIVITY) {
            state.selectedActivityCreditModuleName
        } else {
            state.selectedApplyCreditModuleName
        }
        val toggleOff = moduleName.isNullOrBlank() || moduleName == currentName || moduleIds.isEmpty()
        val nextName = if (toggleOff) null else moduleName
        val nextIds = if (toggleOff) emptyList() else moduleIds
        if (subTab == PocketUniCreditSubTab.ACTIVITY) {
            reloadActivityCreditRecords(accountId, nextName, nextIds)
        } else {
            reloadApplyCreditRecords(accountId, nextName, nextIds)
        }
    }

    private fun reloadActivityCreditRecords(accountId: String, nextName: String?, nextIds: List<Long>) {
        creditActivityRecordsJob?.cancel()
        cancelEnrichJobs(creditEnrichJobs)
        creditActivityRecordsJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    selectedActivityCreditModuleName = nextName,
                    selectedActivityCreditModuleIds = nextIds,
                    isLoadingCreditActivities = true,
                    isLoadingMoreCreditActivities = false,
                )
            }
            val res = creditRepository.listCreditActivities(accountId, page = 1, moduleIds = nextIds)
            mutableUiState.update { cur -> reduceCreditActivityReset(cur, accountId, nextIds, res) }
            if (res is AppResult.Success && mutableUiState.value.selectedActivityCreditModuleIds == nextIds) {
                syncCreditRecordCategories(
                    accountId = accountId,
                    moduleName = nextName,
                    moduleIds = nextIds,
                    activityIds = res.data.list.map { it.id },
                    replaceRunningEnrich = true,
                )
            }
        }
    }

    private fun reloadApplyCreditRecords(accountId: String, nextName: String?, nextIds: List<Long>) {
        creditApplyRecordsJob?.cancel()
        creditApplyRecordsJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    selectedApplyCreditModuleName = nextName,
                    selectedApplyCreditModuleIds = nextIds,
                    isLoadingCreditApplies = true,
                    isLoadingMoreCreditApplies = false,
                )
            }
            val res = creditRepository.listCreditApplies(accountId, page = 1, moduleIds = nextIds)
            mutableUiState.update { cur -> reduceCreditApplyReset(cur, accountId, nextIds, res) }
        }
    }

    fun refreshCredits() {
        val snapshot = mutableUiState.value
        val accountId = snapshot.selectedAccount?.id ?: return
        val actModuleIds = snapshot.selectedActivityCreditModuleIds
        val actModuleName = snapshot.selectedActivityCreditModuleName
        val applyModuleIds = snapshot.selectedApplyCreditModuleIds
        creditsJob?.cancel()
        creditActivityRecordsJob?.cancel()
        creditApplyRecordsJob?.cancel()
        cancelEnrichJobs(creditEnrichJobs)
        creditsJob = viewModelScope.launch {
            mutableUiState.update {
                it.copy(
                    isLoadingCredits = true,
                    isLoadingCreditActivities = false,
                    isLoadingMoreCreditActivities = false,
                    isLoadingCreditApplies = false,
                    isLoadingMoreCreditApplies = false,
                    creditsError = null,
                )
            }
            val overviewDeferred = async { creditRepository.getCreditOverview(accountId) }
            val statsDeferred = async { creditRepository.getHomeStats(accountId) }
            val actModDeferred = async { creditRepository.getActivityModules(accountId) }
            val applyModDeferred = async { creditRepository.getApplyModules(accountId) }
            val actHistDeferred = async {
                creditRepository.listCreditActivities(accountId, page = 1, moduleIds = actModuleIds)
            }
            val applyHistDeferred = async {
                creditRepository.listCreditApplies(accountId, page = 1, moduleIds = applyModuleIds)
            }

            val overview = overviewDeferred.await()
            val stats = statsDeferred.await()
            val actMods = actModDeferred.await()
            val applyMods = applyModDeferred.await()
            val actHist = actHistDeferred.await()
            val applyHist = applyHistDeferred.await()

            mutableUiState.update { cur ->
                reduceCreditsRefresh(
                    cur = cur,
                    accountId = accountId,
                    expectedActModuleIds = actModuleIds,
                    expectedApplyModuleIds = applyModuleIds,
                    overview = overview,
                    stats = stats,
                    actMods = actMods,
                    applyMods = applyMods,
                    actHist = actHist,
                    applyHist = applyHist,
                )
            }
            if (actHist is AppResult.Success && mutableUiState.value.selectedActivityCreditModuleIds == actModuleIds) {
                syncCreditRecordCategories(
                    accountId = accountId,
                    moduleName = actModuleName,
                    moduleIds = actModuleIds,
                    activityIds = actHist.data.list.map { it.id },
                    replaceRunningEnrich = true,
                )
            }
        }
    }

    fun loadMoreCreditRecords() {
        val state = mutableUiState.value
        val accountId = state.selectedAccount?.id ?: return
        if (state.isLoadingCredits) return
        if (state.creditSubTab == PocketUniCreditSubTab.ACTIVITY) {
            val busy = state.isLoadingCreditActivities || state.isLoadingMoreCreditActivities
            if (busy || !state.hasMoreCreditActivities) {
                return
            }
            val nextPage = state.creditActivityPage + 1
            val expectedIds = state.selectedActivityCreditModuleIds
            val moduleName = state.selectedActivityCreditModuleName
            creditActivityRecordsJob?.cancel()
            creditActivityRecordsJob = viewModelScope.launch {
                mutableUiState.update { it.copy(isLoadingMoreCreditActivities = true) }
                val res = creditRepository.listCreditActivities(accountId, page = nextPage, moduleIds = expectedIds)
                mutableUiState.update { cur -> reduceCreditActivityPage(cur, accountId, expectedIds, nextPage, res) }
                if (res is AppResult.Success && mutableUiState.value.selectedActivityCreditModuleIds == expectedIds) {
                    syncCreditRecordCategories(
                        accountId = accountId,
                        moduleName = moduleName,
                        moduleIds = expectedIds,
                        activityIds = res.data.list.map { it.id },
                        replaceRunningEnrich = false,
                    )
                }
            }
        } else {
            if (state.isLoadingCreditApplies || state.isLoadingMoreCreditApplies || !state.hasMoreCreditApplies) {
                return
            }
            val nextPage = state.creditApplyPage + 1
            val expectedIds = state.selectedApplyCreditModuleIds
            creditApplyRecordsJob?.cancel()
            creditApplyRecordsJob = viewModelScope.launch {
                mutableUiState.update { it.copy(isLoadingMoreCreditApplies = true) }
                val res = creditRepository.listCreditApplies(accountId, page = nextPage, moduleIds = expectedIds)
                mutableUiState.update { cur -> reduceCreditApplyPage(cur, accountId, expectedIds, nextPage, res) }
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
        categoryObserveJob?.cancel()
        creditUnitJob?.cancel()
        activitiesJob?.cancel()
        cancelEnrichJobs(activityEnrichJobs)
        filtersJob?.cancel()
        mineJob?.cancel()
        cancelEnrichJobs(mineEnrichJobs)
        creditsJob?.cancel()
        creditActivityRecordsJob?.cancel()
        creditApplyRecordsJob?.cancel()
        cancelEnrichJobs(creditEnrichJobs)
        mutableUiState.update { resetStateForAccountSwitch(it) }
        if (account == null) return
        val accountId = account.id
        categoryObserveJob = viewModelScope.launch {
            activityRepository.categoryCache.observeForAccount(accountId).collectLatest { categories ->
                mutableUiState.update { cur ->
                    if (cur.selectedAccount?.id == accountId) cur.copy(activityCategories = categories) else cur
                }
            }
        }
        creditUnitJob = viewModelScope.launch {
            val unit = accountRepository.getCreditName(accountId)
            mutableUiState.update { cur ->
                if (cur.selectedAccount?.id == accountId) cur.copy(creditUnit = unit) else cur
            }
        }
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
        if (resetPage) {
            cancelEnrichJobs(mineEnrichJobs)
        }
        mineJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingMine = true, mineError = null, isMinePaginationError = false) }
            val loadedIds = when (category) {
                PocketUniMineCategory.JOINED -> {
                    val res = activityRepository.listMyActivities(accountId, page = nextPage)
                    mutableUiState.update { cur -> reduceMineJoinedResult(cur, accountId, resetPage, nextPage, res) }
                    (res as? AppResult.Success)?.data?.list?.map { it.id }.orEmpty()
                }
                PocketUniMineCategory.CAN_SIGN -> {
                    val res = activityRepository.listCanSignActivities(accountId)
                    mutableUiState.update { cur -> reduceMineCanSignResult(cur, accountId, res) }
                    (res as? AppResult.Success)?.data?.map { it.id }.orEmpty()
                }
                PocketUniMineCategory.COLLECTED,
                PocketUniMineCategory.SIGN_IN_TODO,
                PocketUniMineCategory.SIGN_OUT_TODO,
                -> {
                    val res = fetchPagedMineCategory(accountId, category, nextPage)
                    mutableUiState.update { cur ->
                        reduceMinePagedResult(cur, accountId, category, resetPage, nextPage, res)
                    }
                    (res as? AppResult.Success)?.data?.list?.map { it.id }.orEmpty()
                }
            }
            if (loadedIds.isNotEmpty() && mutableUiState.value.selectedAccount?.id == accountId) {
                launchEnrichJob(mineEnrichJobs) {
                    activityRepository.enrichActivityCategories(accountId, loadedIds)
                }
            }
        }
    }

    private fun syncLoadedActivitiesCategories(
        accountId: String,
        selectedFilters: Map<String, Long>,
        activityIds: List<Long>,
        replaceRunningEnrich: Boolean,
    ) {
        if (activityIds.isEmpty() || mutableUiState.value.selectedAccount?.id != accountId) return
        val selectedCategoryId = selectedFilters[CATEGORY_FILTER_KEY]
        val state = mutableUiState.value
        val matchedCategory = selectedCategoryId?.let { catId ->
            state.creditCategoryOptions.firstOrNull { it.effectiveIdForGroup(CATEGORY_FILTER_KEY) == catId }
        }
        if (matchedCategory != null) {
            val selectedSubId = selectedFilters[SUB_CATEGORY_FILTER_KEY] ?: 0L
            val subName = matchedCategory.infoList
                .firstOrNull { it.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY) == selectedSubId }
                ?.name
                .orEmpty()
            activityRepository.categoryCache.recordBatch(
                accountId = accountId,
                activityIds = activityIds,
                info = PocketUniActivityCategoryInfo(
                    categoryId = matchedCategory.effectiveIdForGroup(CATEGORY_FILTER_KEY),
                    categoryName = matchedCategory.name.trim(),
                    subCategoryId = selectedSubId,
                    subCategoryName = subName.trim(),
                ),
            )
            return
        }
        if (replaceRunningEnrich) {
            cancelEnrichJobs(activityEnrichJobs)
        }
        launchEnrichJob(activityEnrichJobs) {
            activityRepository.enrichActivityCategories(accountId, activityIds)
        }
    }

    private fun syncCreditRecordCategories(
        accountId: String,
        moduleName: String?,
        moduleIds: List<Long>,
        activityIds: List<Long>,
        replaceRunningEnrich: Boolean,
    ) {
        if (activityIds.isEmpty() || mutableUiState.value.selectedAccount?.id != accountId) return
        val matchedModule = if (!moduleName.isNullOrBlank()) {
            mutableUiState.value.activityCreditModules?.list?.firstOrNull { it.name == moduleName }
        } else {
            null
        }
        val isSingleExactCategory = !moduleName.isNullOrBlank() &&
            moduleIds.size == 1 &&
            matchedModule?.isOther != 1
        if (isSingleExactCategory) {
            activityRepository.categoryCache.recordBatchIfAbsent(
                accountId = accountId,
                activityIds = activityIds,
                info = PocketUniActivityCategoryInfo(
                    categoryId = moduleIds.first(),
                    categoryName = moduleName.trim(),
                ),
            )
            return
        }
        if (replaceRunningEnrich) {
            cancelEnrichJobs(creditEnrichJobs)
        }
        launchEnrichJob(creditEnrichJobs) {
            activityRepository.enrichActivityCategories(accountId, activityIds)
        }
    }

    private fun cancelEnrichJobs(jobs: MutableSet<Job>) {
        val snapshot = jobs.toList()
        jobs.clear()
        snapshot.forEach { it.cancel() }
    }

    private fun launchEnrichJob(jobs: MutableSet<Job>, block: suspend () -> Unit) {
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            block()
        }
        jobs.add(job)
        job.invokeOnCompletion { jobs.remove(job) }
        job.start()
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

@Suppress("LongParameterList")
private fun reduceCreditsRefresh(
    cur: PocketUniHomeUiState,
    accountId: String,
    expectedActModuleIds: List<Long>,
    expectedApplyModuleIds: List<Long>,
    overview: AppResult<PuCreditOverviewDto>,
    stats: AppResult<PuUserHomeStatsDto>,
    actMods: AppResult<PuCreditModulesDto>,
    applyMods: AppResult<PuCreditModulesDto>,
    actHist: AppResult<PuCreditActivityHistoryDto>,
    applyHist: AppResult<PuCreditApplyHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId) return cur
    val firstFailure = listOf(overview, actMods, actHist)
        .filterIsInstance<AppResult.Failure>()
        .firstOrNull()
    val base = cur.copy(
        homeStats = (stats as? AppResult.Success)?.data ?: cur.homeStats,
        creditOverview = (overview as? AppResult.Success)?.data ?: cur.creditOverview,
        activityCreditModules = (actMods as? AppResult.Success)?.data ?: cur.activityCreditModules,
        applyCreditModules = (applyMods as? AppResult.Success)?.data ?: cur.applyCreditModules,
        isLoadingCredits = false,
        creditsError = if (overview is AppResult.Failure) firstFailure?.error?.toUiText() else null,
    )
    return applyCreditsHistories(base, expectedActModuleIds, expectedApplyModuleIds, actHist, applyHist)
}

private fun applyCreditsHistories(
    base: PocketUniHomeUiState,
    expectedActModuleIds: List<Long>,
    expectedApplyModuleIds: List<Long>,
    actHist: AppResult<PuCreditActivityHistoryDto>,
    applyHist: AppResult<PuCreditApplyHistoryDto>,
): PocketUniHomeUiState {
    val withAct = if (base.selectedActivityCreditModuleIds == expectedActModuleIds && actHist is AppResult.Success) {
        base.copy(
            creditActivities = actHist.data.list,
            creditActivityPage = actHist.data.pageInfo.page.coerceAtLeast(1),
            creditActivityTotalPages = actHist.data.pageInfo.total.coerceAtLeast(1),
        )
    } else {
        base
    }
    return if (withAct.selectedApplyCreditModuleIds == expectedApplyModuleIds && applyHist is AppResult.Success) {
        withAct.copy(
            creditApplies = applyHist.data.list,
            creditApplyPage = applyHist.data.pageInfo.page.coerceAtLeast(1),
            creditApplyTotalPages = applyHist.data.pageInfo.total.coerceAtLeast(1),
        )
    } else {
        withAct
    }
}

private fun reduceCreditActivityReset(
    cur: PocketUniHomeUiState,
    accountId: String,
    expectedIds: List<Long>,
    res: AppResult<PuCreditActivityHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.selectedActivityCreditModuleIds != expectedIds) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditActivities = res.data.list,
            creditActivityPage = res.data.pageInfo.page.coerceAtLeast(1),
            creditActivityTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingCreditActivities = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingCreditActivities = false, statusMessage = res.error.toUiText())
    }
}

private fun reduceCreditApplyReset(
    cur: PocketUniHomeUiState,
    accountId: String,
    expectedIds: List<Long>,
    res: AppResult<PuCreditApplyHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.selectedApplyCreditModuleIds != expectedIds) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditApplies = res.data.list,
            creditApplyPage = res.data.pageInfo.page.coerceAtLeast(1),
            creditApplyTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingCreditApplies = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingCreditApplies = false, statusMessage = res.error.toUiText())
    }
}

private fun reduceCreditActivityPage(
    cur: PocketUniHomeUiState,
    accountId: String,
    expectedIds: List<Long>,
    nextPage: Int,
    res: AppResult<PuCreditActivityHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.selectedActivityCreditModuleIds != expectedIds) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditActivities = mergeCreditActivities(cur.creditActivities, res.data.list),
            creditActivityPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
            creditActivityTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingMoreCreditActivities = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingMoreCreditActivities = false, statusMessage = res.error.toUiText())
    }
}

private fun reduceCreditApplyPage(
    cur: PocketUniHomeUiState,
    accountId: String,
    expectedIds: List<Long>,
    nextPage: Int,
    res: AppResult<PuCreditApplyHistoryDto>,
): PocketUniHomeUiState {
    if (cur.selectedAccount?.id != accountId || cur.selectedApplyCreditModuleIds != expectedIds) return cur
    return when (res) {
        is AppResult.Success -> cur.copy(
            creditApplies = cur.creditApplies + res.data.list,
            creditApplyPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
            creditApplyTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
            isLoadingMoreCreditApplies = false,
        )
        is AppResult.Failure -> cur.copy(isLoadingMoreCreditApplies = false, statusMessage = res.error.toUiText())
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
    creditUnit = "",
    activityCategories = emptyMap(),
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
    selectedActivityCreditModuleName = null,
    selectedActivityCreditModuleIds = emptyList(),
    creditApplies = emptyList(),
    creditApplyPage = 1,
    creditApplyTotalPages = 1,
    selectedApplyCreditModuleName = null,
    selectedApplyCreditModuleIds = emptyList(),
    isLoadingCredits = false,
    isLoadingCreditActivities = false,
    isLoadingMoreCreditActivities = false,
    isLoadingCreditApplies = false,
    isLoadingMoreCreditApplies = false,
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
