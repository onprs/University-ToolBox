package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.license.api.AccessDecision
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseProtectedTarget
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

data class StudyCourseKey(val accountId: String, val courseId: String, val clazzId: String)

data class StudyHubUiState(
    val licenseState: LicenseState = LicenseState.Initializing,
    val accessDecision: AccessDecision = AccessDecision.Denied(
        io.github.onprs.universitytoolbox.core.license.api.AccessDenialReason.EngineInitializing,
    ),
    val isRemoteDisabled: Boolean = false,
    val accounts: List<ChaoxingSharedAccount> = emptyList(),
    val selectedAccountId: String? = null,
    val courses: List<StudyCourseSnapshotEntity> = emptyList(),
    val isCoursesLoaded: Boolean = false,
    val plans: List<StudyPlanEntity> = emptyList(),
    val searchQuery: String = "",
    val isSyncingCourses: Boolean = false,
    val syncingProgressCourseKeys: Set<StudyCourseKey> = emptySet(),
    val syncedProgressCourseKeys: Set<StudyCourseKey> = emptySet(),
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

    companion object {
        fun courseKey(accountId: String, courseId: String, clazzId: String): StudyCourseKey =
            StudyCourseKey(accountId = accountId, courseId = courseId, clazzId = clazzId)

        fun courseKey(course: StudyCourseSnapshotEntity): StudyCourseKey =
            courseKey(course.accountId, course.courseId, course.clazzId)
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
    private val syncingProgressCourseKeys = MutableStateFlow<Set<StudyCourseKey>>(emptySet())
    private val syncedProgressCourseKeys = MutableStateFlow<Set<StudyCourseKey>>(emptySet())
    private val statusMessage = MutableStateFlow<String?>(null)
    private val autoSyncedAccountIds = LinkedHashSet<String>()
    private val accountsNeedingFullProgressRefresh = LinkedHashSet<String>()
    private var courseSyncJob: Job? = null
    private var progressSyncJob: Job? = null
    private var syncingAccountId: String? = null
    private var progressSyncAccountId: String? = null
    private var syncGeneration: Long = 0L
    private var progressGeneration: Long = 0L
    private var lastObservedAccountId: String? = null
    private var lastAutoTargetAccountId: String? = null

    private val accountsFlow: StateFlow<List<ChaoxingSharedAccount>> = sessionProvider.observeAccounts()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val activeAccountIdFlow = combine(accountsFlow, selectedAccountId) { accounts, explicitId ->
        accounts.firstOrNull { it.accountId == explicitId }?.accountId ?: accounts.firstOrNull()?.accountId
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val coursesFlow = activeAccountIdFlow.flatMapLatest { activeId ->
        if (activeId == null) {
            flowOf(ScopedItems<StudyCourseSnapshotEntity>(null, emptyList(), isLoaded = true))
        } else {
            planCoordinator.observeCourseSnapshots(activeId)
                .map { items -> ScopedItems(activeId, items.filter { it.accountId == activeId }, isLoaded = true) }
                .onStart { emit(ScopedItems(activeId, emptyList(), isLoaded = false)) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val plansFlow = activeAccountIdFlow.flatMapLatest { activeId ->
        if (activeId == null) {
            flowOf(ScopedItems<StudyPlanEntity>(null, emptyList(), isLoaded = true))
        } else {
            planCoordinator.observePlans(activeId)
                .map { items -> ScopedItems(activeId, items.filter { it.accountId == activeId }, isLoaded = true) }
                .onStart { emit(ScopedItems(activeId, emptyList(), isLoaded = false)) }
        }
    }

    private val primaryFlow = combine(
        licenseCoordinator.state,
        remoteGovernanceRepository.disabledTools,
        accountsFlow,
        activeAccountIdFlow,
        coursesFlow,
    ) { licenseState, disabledMap, accounts, activeId, scopedCourses ->
        val isDisabled = CHAOXING_STUDY_TOOL_ID in disabledMap
        val decision = licenseCoordinator.evaluateAccess(StudyToolTarget, isRemoteDisabled = isDisabled)
        val matchedScope = activeId != null && scopedCourses.accountId == activeId
        val isolatedCourses = if (matchedScope) scopedCourses.items else emptyList()
        val coursesLoaded = activeId == null || (matchedScope && scopedCourses.isLoaded)
        StudyHubUiState(
            licenseState = licenseState,
            accessDecision = decision,
            isRemoteDisabled = isDisabled,
            accounts = accounts,
            selectedAccountId = activeId,
            courses = isolatedCourses,
            isCoursesLoaded = coursesLoaded,
        )
    }

    private val syncOverlayFlow = combine(
        searchQuery,
        isSyncingCourses,
        syncingProgressCourseKeys,
        syncedProgressCourseKeys,
        statusMessage,
    ) { query, syncing, progressKeys, syncedKeys, message ->
        SyncOverlay(
            searchQuery = query,
            isSyncingCourses = syncing,
            syncingProgressCourseKeys = progressKeys,
            syncedProgressCourseKeys = syncedKeys,
            statusMessage = message,
        )
    }

    val uiState: StateFlow<StudyHubUiState> = combine(
        primaryFlow,
        plansFlow,
        syncOverlayFlow,
    ) { base, scopedPlans, overlay ->
        val activeId = base.selectedAccountId
        val isolatedPlans = if (activeId != null && scopedPlans.accountId == activeId) {
            scopedPlans.items
        } else {
            emptyList()
        }
        base.copy(
            plans = isolatedPlans,
            searchQuery = overlay.searchQuery,
            isSyncingCourses = overlay.isSyncingCourses,
            syncingProgressCourseKeys = overlay.syncingProgressCourseKeys,
            syncedProgressCourseKeys = overlay.syncedProgressCourseKeys,
            statusMessage = overlay.statusMessage,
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
        selectedAccountId.value = accountId
        statusMessage.value = null
    }

    fun updateSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun syncCourses() {
        val accountId = resolveCurrentSelectedAccountId() ?: return
        syncCoursesForAccount(accountId = accountId, showSuccessMessage = true, forceDiscoverAll = true)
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
                val activeValidIds = ctx.accounts
                    .filter { it.isSessionActive }
                    .mapTo(HashSet()) { it.accountId }
                autoSyncedAccountIds.retainAll(activeValidIds)
                accountsNeedingFullProgressRefresh.retainAll(activeValidIds)
                syncedProgressCourseKeys.update { keys ->
                    keys.filter { it.accountId in activeValidIds }.toSet()
                }

                val resolvedId = ctx.resolvedAccount?.accountId
                if (lastObservedAccountId != resolvedId) {
                    lastObservedAccountId = resolvedId
                    statusMessage.value = null
                    if (syncingAccountId != null && syncingAccountId != resolvedId) {
                        cancelCourseSync()
                    }
                    if (progressSyncAccountId != null && progressSyncAccountId != resolvedId) {
                        cancelProgressSync()
                    }
                }

                val autoTargetId = if (ctx.granted && ctx.resolvedAccount?.isSessionActive == true) {
                    resolvedId
                } else {
                    null
                }
                if (lastAutoTargetAccountId != autoTargetId) {
                    lastAutoTargetAccountId = autoTargetId
                    if (autoTargetId != null) {
                        if (autoTargetId !in autoSyncedAccountIds) {
                            syncCoursesForAccount(
                                accountId = autoTargetId,
                                showSuccessMessage = false,
                                forceDiscoverAll = true,
                            )
                        } else {
                            resumePendingCourseProgressSync(autoTargetId)
                        }
                    }
                }
            }
        }
    }

    private fun syncCoursesForAccount(accountId: String, showSuccessMessage: Boolean, forceDiscoverAll: Boolean) {
        if (courseSyncJob?.isActive == true && syncingAccountId == accountId) {
            return
        }
        cancelCourseSync()
        cancelProgressSync()
        if (forceDiscoverAll) {
            syncedProgressCourseKeys.update { keys -> keys.filterNot { it.accountId == accountId }.toSet() }
        }
        val generation = ++syncGeneration
        syncingAccountId = accountId
        isSyncingCourses.value = true
        statusMessage.value = null
        courseSyncJob = viewModelScope.launch {
            var syncedOk = false
            try {
                val res = planCoordinator.syncCourses(accountId)
                syncedOk = handleCourseSyncResult(accountId, generation, showSuccessMessage, forceDiscoverAll, res)
            } finally {
                if (syncGeneration == generation) {
                    courseSyncJob = null
                    syncingAccountId = null
                    isSyncingCourses.value = false
                }
            }
            if (syncedOk && syncGeneration == generation && resolveCurrentSelectedAccountId() == accountId) {
                startCourseProgressSync(accountId = accountId, includeAlreadySynced = forceDiscoverAll)
            }
        }
    }

    private fun handleCourseSyncResult(
        accountId: String,
        generation: Long,
        showSuccessMessage: Boolean,
        forceDiscoverAll: Boolean,
        res: AppResult<List<*>>,
    ): Boolean {
        if (syncGeneration != generation) return false
        return when (res) {
            is AppResult.Success -> {
                autoSyncedAccountIds += accountId
                if (forceDiscoverAll) accountsNeedingFullProgressRefresh += accountId
                if (showSuccessMessage && resolveCurrentSelectedAccountId() == accountId) {
                    statusMessage.value = "已同步 ${res.data.size} 门课程"
                }
                true
            }

            is AppResult.Failure -> {
                if (resolveCurrentSelectedAccountId() == accountId) {
                    statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                }
                false
            }
        }
    }

    private fun resumePendingCourseProgressSync(accountId: String) {
        if (progressSyncJob?.isActive == true && progressSyncAccountId == accountId) return
        val needFullRefresh = accountId in accountsNeedingFullProgressRefresh
        startCourseProgressSync(accountId = accountId, includeAlreadySynced = needFullRefresh)
    }

    private fun startCourseProgressSync(accountId: String, includeAlreadySynced: Boolean) {
        cancelProgressSync()
        val generation = ++progressGeneration
        progressSyncAccountId = accountId
        progressSyncJob = viewModelScope.launch {
            try {
                val targets = resolveProgressSyncTargets(accountId, includeAlreadySynced)
                if (targets.isEmpty()) {
                    if (includeAlreadySynced && progressGeneration == generation) {
                        accountsNeedingFullProgressRefresh.remove(accountId)
                    }
                    return@launch
                }
                runProgressSyncBatch(accountId, generation, includeAlreadySynced, targets)
            } finally {
                if (progressGeneration == generation) {
                    progressSyncJob = null
                    progressSyncAccountId = null
                    syncingProgressCourseKeys.value = emptySet()
                }
            }
        }
    }

    private suspend fun resolveProgressSyncTargets(
        accountId: String,
        includeAlreadySynced: Boolean,
    ): List<StudyCourseSnapshotEntity> {
        val snapshots = planCoordinator.getCourseSnapshots(accountId)
            .filter { it.accountId == accountId && it.platformState != COURSE_STATE_CLOSED }
        val refreshedThisSession = syncedProgressCourseKeys.value
        val unsyncedInDb = snapshots.filter { !hasSyncedCourseProgress(it, refreshedThisSession) }
        if (!includeAlreadySynced) return unsyncedInDb
        val remainingCached = snapshots.filter {
            hasSyncedCourseProgress(it, refreshedThisSession) &&
                StudyHubUiState.courseKey(it) !in refreshedThisSession
        }
        return unsyncedInDb + remainingCached
    }

    private suspend fun runProgressSyncBatch(
        accountId: String,
        generation: Long,
        includeAlreadySynced: Boolean,
        targets: List<StudyCourseSnapshotEntity>,
    ) {
        if (progressGeneration == generation) {
            syncingProgressCourseKeys.value = targets.mapTo(LinkedHashSet()) { StudyHubUiState.courseKey(it) }
        }
        val semaphore = Semaphore(PROGRESS_SYNC_CONCURRENCY)
        val aborted = AtomicBoolean(false)
        coroutineScope {
            targets.forEach { course ->
                launch {
                    discoverSingleCourseProgress(accountId, generation, course, semaphore, aborted)
                }
            }
        }
        if (includeAlreadySynced && !aborted.get() && progressGeneration == generation) {
            accountsNeedingFullProgressRefresh.remove(accountId)
        }
    }

    private suspend fun discoverSingleCourseProgress(
        accountId: String,
        generation: Long,
        course: StudyCourseSnapshotEntity,
        semaphore: Semaphore,
        aborted: AtomicBoolean,
    ) {
        val key = StudyHubUiState.courseKey(course)
        try {
            semaphore.withPermit {
                if (aborted.get() || progressGeneration != generation) return@withPermit
                val ref = CxCourseRef(courseId = course.courseId, classId = course.clazzId, cpi = course.cpi)
                val res = planCoordinator.discoverCourse(accountId, ref, allowCreateIfMissing = false)
                if (res is AppResult.Success && progressGeneration == generation) {
                    syncedProgressCourseKeys.update { it + key }
                } else if (res is AppResult.Failure && shouldAbortProgressBatch(res.error)) {
                    aborted.set(true)
                }
            }
        } finally {
            if (progressGeneration == generation) {
                syncingProgressCourseKeys.update { it - key }
            }
        }
    }

    private fun hasSyncedCourseProgress(
        course: StudyCourseSnapshotEntity,
        refreshedThisSession: Set<StudyCourseKey>,
    ): Boolean = StudyHubUiState.courseKey(course) in refreshedThisSession ||
        course.totalTaskPoints > 0 ||
        course.platformModifiedAt > 0L ||
        (course.chaptersJson.isNotBlank() && course.chaptersJson != "[]")

    private fun shouldAbortProgressBatch(error: DomainError): Boolean {
        if (error is DomainError.Unauthorized || error is DomainError.Unsupported) return true
        val failureClass = StudyNativeErrorCodec.decode(error.message).failureClass
        return failureClass == "identity_invalid" || failureClass == "forbidden"
    }

    private fun resolveCurrentSelectedAccountId(): String? {
        val accounts = accountsFlow.value
        val explicitId = selectedAccountId.value
        return accounts.firstOrNull { it.accountId == explicitId }?.accountId
            ?: accounts.firstOrNull()?.accountId
            ?: lastObservedAccountId
    }

    private fun cancelCourseSync() {
        syncGeneration++
        courseSyncJob?.cancel()
        courseSyncJob = null
        syncingAccountId = null
        isSyncingCourses.value = false
    }

    private fun cancelProgressSync() {
        progressGeneration++
        progressSyncJob?.cancel()
        progressSyncJob = null
        progressSyncAccountId = null
        syncingProgressCourseKeys.value = emptySet()
    }

    override fun onCleared() {
        cancelCourseSync()
        cancelProgressSync()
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

    private data class ScopedItems<T>(val accountId: String?, val items: List<T>, val isLoaded: Boolean)

    private data class SyncOverlay(
        val searchQuery: String,
        val isSyncingCourses: Boolean,
        val syncingProgressCourseKeys: Set<StudyCourseKey>,
        val syncedProgressCourseKeys: Set<StudyCourseKey>,
        val statusMessage: String?,
    )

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
        const val PROGRESS_SYNC_CONCURRENCY = 2
        const val COURSE_STATE_CLOSED = "closed"
    }
}
