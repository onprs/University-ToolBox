package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.license.api.AccessDecision
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseProtectedTarget
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StudyHubUiState(
    val licenseState: LicenseState = LicenseState.Initializing,
    val accessDecision: AccessDecision = AccessDecision.Denied(
        io.github.onprs.universitytoolbox.core.license.api.AccessDenialReason.EngineInitializing,
    ),
    val isRemoteDisabled: Boolean = false,
    val accounts: List<ChaoxingSharedAccount> = emptyList(),
    val selectedAccountId: String? = null,
    val courses: List<StudyCourseSnapshotEntity> = emptyList(),
    val plans: List<StudyPlanEntity> = emptyList(),
    val searchQuery: String = "",
    val isSyncingCourses: Boolean = false,
    val statusMessage: String? = null,
) {
    val selectedAccount: ChaoxingSharedAccount?
        get() = accounts.firstOrNull { it.accountId == selectedAccountId } ?: accounts.firstOrNull()

    val filteredCourses: List<StudyCourseSnapshotEntity>
        get() {
            val q = searchQuery.trim()
            if (q.isEmpty()) return courses
            return courses.filter { course ->
                course.title.contains(q, ignoreCase = true) ||
                    course.teacher.contains(q, ignoreCase = true)
            }
        }
}

@HiltViewModel
class StudyHubViewModel @Inject constructor(
    private val sessionProvider: ChaoxingAccountSessionProvider,
    private val planCoordinator: StudyPlanCoordinator,
    private val licenseCoordinator: LicenseCoordinator,
    private val remoteGovernanceRepository: RemoteGovernanceRepository,
) : ViewModel() {

    private val selectedAccountId = MutableStateFlow<String?>(null)
    private val searchQuery = MutableStateFlow("")
    private val isSyncingCourses = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val autoSyncedAccountIds = LinkedHashSet<String>()
    private var latestAccounts: List<ChaoxingSharedAccount> = emptyList()
    private var courseSyncJob: Job? = null
    private var syncingAccountId: String? = null
    private var syncGeneration: Long = 0L
    private var lastObservedAccountId: String? = null
    private var lastAutoTargetAccountId: String? = null

    private val accountsFlow = sessionProvider.observeAccounts()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val coursesFlow = combine(accountsFlow, selectedAccountId) { accounts, explicitId ->
        accounts.firstOrNull { it.accountId == explicitId }?.accountId ?: accounts.firstOrNull()?.accountId
    }.flatMapLatest { activeId ->
        if (activeId == null) flowOf(emptyList()) else planCoordinator.observeCourseSnapshots(activeId)
    }

    private val primaryFlow = combine(
        licenseCoordinator.state,
        remoteGovernanceRepository.disabledTools,
        accountsFlow,
        selectedAccountId,
        coursesFlow,
    ) { licenseState, disabledMap, accounts, explicitId, courses ->
        val isDisabled = CHAOXING_STUDY_TOOL_ID in disabledMap
        val decision = licenseCoordinator.evaluateAccess(StudyToolTarget, isRemoteDisabled = isDisabled)
        val resolvedAccountId = accounts.firstOrNull { it.accountId == explicitId }?.accountId
            ?: accounts.firstOrNull()?.accountId
        StudyHubUiState(
            licenseState = licenseState,
            accessDecision = decision,
            isRemoteDisabled = isDisabled,
            accounts = accounts,
            selectedAccountId = resolvedAccountId,
            courses = courses,
        )
    }

    val uiState: StateFlow<StudyHubUiState> = combine(
        primaryFlow,
        planCoordinator.observePlans(),
        searchQuery,
        isSyncingCourses,
        statusMessage,
    ) { base, plans, query, syncing, message ->
        base.copy(
            plans = plans,
            searchQuery = query,
            isSyncingCourses = syncing,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = StudyHubUiState(
            licenseState = licenseCoordinator.state.value,
            accessDecision = licenseCoordinator.evaluateAccess(
                target = StudyToolTarget,
                isRemoteDisabled = remoteGovernanceRepository.isToolDisabled(CHAOXING_STUDY_TOOL_ID),
            ),
        ),
    )

    init {
        viewModelScope.launch {
            planCoordinator.recoverInterruptedTasks()
        }
        observeAccountAndAutoSync()
    }

    fun selectAccount(accountId: String) {
        if (syncingAccountId != null && syncingAccountId != accountId) {
            cancelCourseSync()
        }
        selectedAccountId.value = accountId
        statusMessage.value = null
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun syncCourses() {
        val accountId = resolveCurrentSelectedAccountId() ?: return
        syncCoursesForAccount(accountId = accountId, showSuccessMessage = true)
    }

    private fun observeAccountAndAutoSync() {
        viewModelScope.launch {
            combine(
                licenseCoordinator.state,
                remoteGovernanceRepository.disabledTools,
                accountsFlow,
                selectedAccountId,
            ) { _, disabledMap, accounts, explicitId ->
                val granted = licenseCoordinator.evaluateAccess(
                    target = StudyToolTarget,
                    isRemoteDisabled = CHAOXING_STUDY_TOOL_ID in disabledMap,
                ) is AccessDecision.Granted
                val resolved = accounts.firstOrNull { it.accountId == explicitId } ?: accounts.firstOrNull()
                AutoSyncContext(granted = granted, accounts = accounts, resolvedAccount = resolved)
            }.distinctUntilChanged().collect { ctx ->
                latestAccounts = ctx.accounts
                val activeValidIds = ctx.accounts
                    .filter { it.isSessionActive }
                    .mapTo(HashSet()) { it.accountId }
                autoSyncedAccountIds.retainAll(activeValidIds)

                val resolvedId = ctx.resolvedAccount?.accountId
                if (lastObservedAccountId != resolvedId) {
                    lastObservedAccountId = resolvedId
                    statusMessage.value = null
                    if (syncingAccountId != null && syncingAccountId != resolvedId) {
                        cancelCourseSync()
                    }
                }

                val autoTargetId = if (ctx.granted && ctx.resolvedAccount?.isSessionActive == true) {
                    resolvedId
                } else {
                    null
                }
                if (lastAutoTargetAccountId != autoTargetId) {
                    lastAutoTargetAccountId = autoTargetId
                    if (autoTargetId != null && autoTargetId !in autoSyncedAccountIds) {
                        syncCoursesForAccount(accountId = autoTargetId, showSuccessMessage = false)
                    }
                }
            }
        }
    }

    private fun syncCoursesForAccount(accountId: String, showSuccessMessage: Boolean) {
        if (courseSyncJob?.isActive == true && syncingAccountId == accountId) {
            return
        }
        cancelCourseSync()
        val generation = ++syncGeneration
        syncingAccountId = accountId
        isSyncingCourses.value = true
        statusMessage.value = null
        courseSyncJob = viewModelScope.launch {
            try {
                when (val res = planCoordinator.syncCourses(accountId)) {
                    is AppResult.Success -> {
                        if (syncGeneration == generation) {
                            autoSyncedAccountIds += accountId
                            if (showSuccessMessage && resolveCurrentSelectedAccountId() == accountId) {
                                statusMessage.value = "已同步 ${res.data.size} 门课程"
                            }
                        }
                    }

                    is AppResult.Failure -> {
                        if (syncGeneration == generation && resolveCurrentSelectedAccountId() == accountId) {
                            statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                        }
                    }
                }
            } finally {
                if (syncGeneration == generation) {
                    courseSyncJob = null
                    syncingAccountId = null
                    isSyncingCourses.value = false
                }
            }
        }
    }

    private fun resolveCurrentSelectedAccountId(): String? {
        val explicitId = selectedAccountId.value
        return latestAccounts.firstOrNull { it.accountId == explicitId }?.accountId
            ?: latestAccounts.firstOrNull()?.accountId
            ?: lastObservedAccountId
    }

    private fun cancelCourseSync() {
        syncGeneration++
        courseSyncJob?.cancel()
        courseSyncJob = null
        syncingAccountId = null
        isSyncingCourses.value = false
    }

    override fun onCleared() {
        cancelCourseSync()
        super.onCleared()
    }

    fun pausePlan(planId: String) {
        viewModelScope.launch { planCoordinator.pausePlan(planId) }
    }

    fun resumePlan(planId: String) {
        viewModelScope.launch {
            val res = planCoordinator.resumePlan(planId)
            if (res is AppResult.Failure) {
                statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
        }
    }

    fun deletePlan(planId: String) {
        viewModelScope.launch { planCoordinator.deletePlan(planId) }
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private data class AutoSyncContext(
        val granted: Boolean,
        val accounts: List<ChaoxingSharedAccount>,
        val resolvedAccount: ChaoxingSharedAccount?,
    )

    private object StudyToolTarget : LicenseProtectedTarget {
        override val id: String = CHAOXING_STUDY_TOOL_ID
        override val requiredTier: LicenseTier = LicenseTier.PRO
        override val scopeId: String = CHAOXING_STUDY_TOOL_ID
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
