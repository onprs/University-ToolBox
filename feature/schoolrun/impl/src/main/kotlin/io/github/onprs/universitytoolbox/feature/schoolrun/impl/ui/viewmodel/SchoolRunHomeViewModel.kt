package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.BatchUploadReport
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.LedgerAuditReport
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.LedgerBatchItem
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordDeleteFilter
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordDeleteScope
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordSortOrder
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccessGuard
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccountRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunDashboardSnapshot
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRuleResolver
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulatedTrack
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationDirection
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationUploadPlan
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.UploadProgressSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class SchoolRunHomeTab {
    SIMULATE,
    RECORDS,
    LEDGER,
}

enum class LedgerOperation {
    AUDIT,
    PRUNE,
    ADOPT,
    FORGET,
}

enum class RecordListFilter {
    ALL,
    VALID,
    INVALID,
    PAST,
    FUTURE,
    MANAGED,
}

data class SimulationFormState(
    val direction: SimulationDirection = SimulationDirection.TODAY,
    val daysInput: String = "1",
    val offsetInput: String = "0",
    val centerPaceInput: String = "5.6",
    val customDistanceInput: String = "",
    val fixedStartTimeInput: String = "07:30",
    val randomize: Boolean = true,
    val paceBandInput: String = "0.6",
    val jitterMetersInput: String = "2.0",
    val customTimeWindowInput: String = "",
    val seedInput: String = "",
) {
    fun toPlanOrError(): Result<SimulationUploadPlan> = runCatching {
        val days = parseValidDays()
        val offset = parseNonNegativeInt(offsetInput, "起始偏移天数")
        val centerPace = centerPaceInput.trim().toDoubleOrNull()
            ?: throw IllegalArgumentException("请输入有效的中心配速")
        require(centerPace > 0.0) { "中心配速必须大于 0" }
        val customDist = parseOptionalDistance()
        val paceBand = parseNonNegativeDouble(paceBandInput, "0.6", "配速浮动带宽")
        val jitter = parseNonNegativeDouble(jitterMetersInput, "2.0", "轨迹抖动半径")
        val seed = seedInput.trim().takeIf { it.isNotEmpty() }?.let { raw ->
            raw.toLongOrNull() ?: throw IllegalArgumentException("随机种子需为整数")
        }
        val fixedMinute = SchoolRunRuleResolver.parseHourMinute(
            fixedStartTimeInput,
            SimulationUploadPlan.DEFAULT_FIXED_START_MINUTE,
        )
        SimulationUploadPlan(
            days = days,
            direction = direction,
            startOffsetDays = offset,
            centerPaceMinPerKm = centerPace,
            fixedStartMinuteOfDay = fixedMinute,
            customDistanceMeters = customDist,
            randomize = randomize,
            paceBand = paceBand,
            customTimeWindowMinutes = parseOptionalWindow(customTimeWindowInput),
            jitterMeters = jitter,
            seed = seed,
        )
    }

    private fun parseValidDays(): Int {
        if (direction == SimulationDirection.TODAY) return 1
        val parsed = daysInput.trim().toIntOrNull()
        require(parsed != null && parsed in 1..SimulationUploadPlan.MAX_BATCH_DAYS) {
            "天数需为 1 至 ${SimulationUploadPlan.MAX_BATCH_DAYS} 的整数"
        }
        return parsed
    }

    private fun parseNonNegativeInt(raw: String, label: String): Int {
        val parsed = raw.trim().ifEmpty { "0" }.toIntOrNull()
            ?: throw IllegalArgumentException("${label}需为非负整数")
        require(parsed >= 0) { "${label}不能为负数" }
        return parsed
    }

    private fun parseNonNegativeDouble(raw: String, fallback: String, label: String): Double =
        raw.trim().ifEmpty { fallback }.toDoubleOrNull()?.coerceAtLeast(0.0)
            ?: throw IllegalArgumentException("${label}需为数字")

    private fun parseOptionalDistance(): Double? {
        val clean = customDistanceInput.trim()
        if (clean.isEmpty()) return null
        val value = clean.toDoubleOrNull()
        require(value != null && value >= MIN_CUSTOM_DISTANCE_METERS) {
            "自定义距离需为不小于 100 米的数值"
        }
        return value
    }

    private fun parseOptionalWindow(raw: String): Pair<Int, Int>? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val parts = clean.split('-')
        require(parts.size == 2) { "自定义时段格式需为 HH:mm-HH:mm" }
        val start = SchoolRunRuleResolver.parseHourMinute(parts[0], -1)
        val end = SchoolRunRuleResolver.parseHourMinute(parts[1], -1)
        require(start >= 0 && end >= 0) { "自定义时段格式需为 HH:mm-HH:mm" }
        return start to end
    }

    private companion object {
        const val MIN_CUSTOM_DISTANCE_METERS = 100.0
    }
}

data class BatchDeleteDraft(
    val scope: RecordDeleteScope = RecordDeleteScope.PAST,
    val order: RecordSortOrder = RecordSortOrder.NEWEST,
    val countInput: String = "5",
    val fromDateInput: String = "",
    val toDateInput: String = "",
    val previewMatches: List<SunshineRunRecordDto>? = null,
)

data class SchoolRunHomeUiState(
    val isAllowed: Boolean = true,
    val selectedTab: SchoolRunHomeTab = SchoolRunHomeTab.SIMULATE,
    val accounts: List<SchoolRunAccountEntity> = emptyList(),
    val selectedAccount: SchoolRunAccountEntity? = null,
    val isDashboardLoading: Boolean = false,
    val dashboard: SchoolRunDashboardSnapshot? = null,
    val dashboardError: String? = null,
    val isSwappingCheckpoints: Boolean = false,
    val previewTrack: SimulatedTrack? = null,
    val simulationForm: SimulationFormState = SimulationFormState(),
    val isUploading: Boolean = false,
    val uploadProgress: UploadProgressSnapshot? = null,
    val lastUploadReport: BatchUploadReport? = null,
    val isRecordsLoading: Boolean = false,
    val serverRecords: List<SunshineRunRecordDto> = emptyList(),
    val serverTotalRunsFromStats: Int = 0,
    val recordsCountMismatch: Boolean = false,
    val recordsError: String? = null,
    val recordFilter: RecordListFilter = RecordListFilter.ALL,
    val batchDeleteDraft: BatchDeleteDraft = BatchDeleteDraft(),
    val ledgerBatches: List<LedgerBatchItem> = emptyList(),
    val auditReport: LedgerAuditReport? = null,
    val isLedgerBusy: Boolean = false,
    val statusMessage: SchoolRunUiText? = null,
) {
    val managedRecordIds: Set<String>
        get() = ledgerBatches.flatMapTo(HashSet()) { it.recordIds }

    fun filteredServerRecords(nowEpochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): List<SunshineRunRecordDto> {
        val today = Instant.ofEpochMilli(nowEpochMs).atZone(zoneId).toLocalDate()
        val managed = managedRecordIds
        return serverRecords.filter { rec ->
            val day = Instant.ofEpochMilli(rec.startTime).atZone(zoneId).toLocalDate()
            when (recordFilter) {
                RecordListFilter.ALL -> true
                RecordListFilter.VALID -> rec.valid
                RecordListFilter.INVALID -> !rec.valid
                RecordListFilter.PAST -> day.isBefore(today)
                RecordListFilter.FUTURE -> day.isAfter(today)
                RecordListFilter.MANAGED -> rec.id in managed
            }
        }
    }
}

@HiltViewModel
class SchoolRunHomeViewModel @Inject constructor(
    private val accessGuard: SchoolRunAccessGuard,
    private val accountRepository: SchoolRunAccountRepository,
    private val repository: SchoolRunRepository,
    private val timeProvider: TimeProvider,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SchoolRunHomeUiState(isAllowed = accessGuard.isAllowed()))
    val uiState: StateFlow<SchoolRunHomeUiState> = _uiState.asStateFlow()

    private var ledgerObserverJob: Job? = null
    private var uploadJob: Job? = null
    private var lastAccountId: String? = null

    init {
        viewModelScope.launch {
            accessGuard.observeAllowed().collect { allowed ->
                _uiState.update { it.copy(isAllowed = allowed) }
                if (allowed && _uiState.value.selectedAccount != null && _uiState.value.dashboard == null) {
                    refreshDashboard()
                }
            }
        }
        viewModelScope.launch {
            accountRepository.observeAccounts().collect { accounts ->
                val active = accounts.firstOrNull { it.isSelected } ?: accounts.firstOrNull()
                val switched = active?.id != lastAccountId
                lastAccountId = active?.id
                _uiState.update { state ->
                    if (switched) {
                        state.copy(
                            accounts = accounts,
                            selectedAccount = active,
                            dashboard = null,
                            dashboardError = null,
                            previewTrack = null,
                            lastUploadReport = null,
                            serverRecords = emptyList(),
                            recordsError = null,
                            auditReport = null,
                            batchDeleteDraft = BatchDeleteDraft(),
                        )
                    } else {
                        state.copy(accounts = accounts, selectedAccount = active)
                    }
                }
                if (switched) {
                    rebindLedgerObserver(active?.id)
                    if (active != null && _uiState.value.isAllowed) {
                        refreshDashboard()
                    }
                }
            }
        }
    }

    fun selectTab(tab: SchoolRunHomeTab) {
        _uiState.update { it.copy(selectedTab = tab) }
        val account = _uiState.value.selectedAccount ?: return
        when (tab) {
            SchoolRunHomeTab.SIMULATE -> if (_uiState.value.dashboard == null) refreshDashboard()
            SchoolRunHomeTab.RECORDS -> refreshRecords(account.id)
            SchoolRunHomeTab.LEDGER -> Unit
        }
    }

    fun selectAccount(accountId: String) {
        viewModelScope.launch {
            accountRepository.selectAccount(accountId)
        }
    }

    fun refreshCurrentTab() {
        val account = _uiState.value.selectedAccount ?: return
        when (_uiState.value.selectedTab) {
            SchoolRunHomeTab.SIMULATE -> refreshDashboard()
            SchoolRunHomeTab.RECORDS -> refreshRecords(account.id)
            SchoolRunHomeTab.LEDGER -> auditLedger()
        }
    }

    fun swapCheckpoints() {
        val account = _uiState.value.selectedAccount ?: return
        val currentGroupKey = _uiState.value.dashboard?.assignedCheckpoints?.groupKey
        val exclude = listOfNotNull(currentGroupKey?.takeIf { it.isNotBlank() })
        viewModelScope.launch {
            _uiState.update { it.copy(isSwappingCheckpoints = true) }
            when (val res = repository.refreshCheckpoints(account.id, excludeGroupTags = exclude)) {
                is AppResult.Success -> _uiState.update { state ->
                    val updatedDash = state.dashboard?.copy(
                        assignedCheckpoints = res.data,
                        campusZone = state.dashboard.campusZone.ifEmpty { res.data.schoolZone },
                    )
                    val preview = updatedDash?.let { buildPreview(it, state.simulationForm) }
                    state.copy(
                        isSwappingCheckpoints = false,
                        dashboard = updatedDash,
                        previewTrack = preview,
                    )
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isSwappingCheckpoints = false,
                        statusMessage = SchoolRunUiText.Plain(res.error.message),
                    )
                }
            }
        }
    }

    fun updateSimulationForm(transform: (SimulationFormState) -> SimulationFormState) {
        _uiState.update { state ->
            state.copy(simulationForm = transform(state.simulationForm))
        }
    }

    fun regeneratePreviewTrack() {
        val dash = _uiState.value.dashboard ?: return
        val plan = _uiState.value.simulationForm.toPlanOrError().getOrElse { err ->
            _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain(err.message.orEmpty())) }
            return
        }
        val cps = dash.assignedCheckpoints.checkpoints.map { LatLngPointDto(it.latitude, it.longitude) }
        if (cps.isEmpty()) {
            _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain("当前没有可用的打卡点")) }
            return
        }
        val track = repository.generatePreviewTrack(
            checkpoints = cps,
            rules = dash.rules,
            plan = plan,
            requiredDistanceMeters = dash.assignedCheckpoints.requiredDistanceMeters,
        )
        _uiState.update { it.copy(previewTrack = track) }
    }

    fun startSimulationUpload() {
        val state = _uiState.value
        val account = state.selectedAccount ?: return
        val dash = state.dashboard
        if (state.isUploading) return
        if (dash == null) {
            _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain("请先等待本校规则和打卡点加载完成")) }
            return
        }
        val plan = state.simulationForm.toPlanOrError().getOrElse { err ->
            _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain(err.message.orEmpty())) }
            return
        }
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isUploading = true,
                    uploadProgress = UploadProgressSnapshot(
                        completed = 0,
                        total = if (plan.direction == SimulationDirection.TODAY) 1 else plan.days,
                        latestResult = null,
                    ),
                    lastUploadReport = null,
                )
            }
            val result = repository.executeUploadPlan(
                accountId = account.id,
                plan = plan,
                rules = dash.rules,
                assignedCheckpoints = dash.assignedCheckpoints,
                onProgress = { progress ->
                    _uiState.update { it.copy(uploadProgress = progress) }
                },
            )
            when (result) {
                is AppResult.Success -> {
                    val report = result.data
                    val msg = if (report.cancelled) {
                        SchoolRunUiText.Resource(
                            R.string.schoolrun_upload_cancelled_msg,
                            listOf(report.allUploadedIds.size),
                        )
                    } else {
                        SchoolRunUiText.Resource(
                            R.string.schoolrun_upload_completed_msg,
                            listOf(report.validIds.size, report.invalidIds.size),
                        )
                    }
                    _uiState.update {
                        it.copy(
                            isUploading = false,
                            uploadProgress = null,
                            lastUploadReport = report,
                            dashboard = report.statsAfter?.let { nextStats -> it.dashboard?.copy(stats = nextStats) }
                                ?: it.dashboard,
                            statusMessage = msg,
                        )
                    }
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isUploading = false,
                        uploadProgress = null,
                        statusMessage = SchoolRunUiText.Plain(result.error.message),
                    )
                }
            }
        }
    }

    fun cancelSimulationUpload() {
        uploadJob?.cancel()
    }

    fun selectRecordFilter(filter: RecordListFilter) {
        _uiState.update { it.copy(recordFilter = filter) }
    }

    fun deleteSingleRecord(recordId: String) {
        val account = _uiState.value.selectedAccount ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isRecordsLoading = true) }
            when (val res = repository.deleteRecordsSafely(account.id, listOf(recordId))) {
                is AppResult.Success -> {
                    val summary = res.data
                    _uiState.update {
                        it.copy(
                            statusMessage = SchoolRunUiText.Resource(
                                R.string.schoolrun_delete_done_msg,
                                listOf(
                                    summary.deletedCount,
                                    summary.alreadyGoneCount,
                                    summary.skippedForeignCount,
                                ),
                            ),
                        )
                    }
                    refreshRecords(account.id)
                    refreshDashboardStatsOnly(account.id)
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isRecordsLoading = false,
                        statusMessage = SchoolRunUiText.Plain(res.error.message),
                    )
                }
            }
        }
    }

    fun updateBatchDeleteDraft(transform: (BatchDeleteDraft) -> BatchDeleteDraft) {
        _uiState.update { state ->
            state.copy(batchDeleteDraft = transform(state.batchDeleteDraft).copy(previewMatches = null))
        }
    }

    fun previewBatchDelete() {
        val draft = _uiState.value.batchDeleteDraft
        val count = draft.countInput.trim().toIntOrNull()
        if (count == null || count <= 0) {
            _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain("删除条数需为正整数")) }
            return
        }
        val fromDate = parseOptionalLocalDate(draft.fromDateInput)
            .getOrElse { err ->
                _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain(err.message.orEmpty())) }
                return
            }
        val toDate = parseOptionalLocalDate(draft.toDateInput)
            .getOrElse { err ->
                _uiState.update { it.copy(statusMessage = SchoolRunUiText.Plain(err.message.orEmpty())) }
                return
            }
        val matched = repository.pickRecordsForDeletion(
            records = _uiState.value.serverRecords,
            filter = RecordDeleteFilter(
                scope = draft.scope,
                count = count,
                order = draft.order,
                fromDate = fromDate,
                toDate = toDate,
            ),
        )
        _uiState.update { it.copy(batchDeleteDraft = draft.copy(previewMatches = matched)) }
    }

    fun confirmBatchDelete() {
        val account = _uiState.value.selectedAccount ?: return
        val targets = _uiState.value.batchDeleteDraft.previewMatches.orEmpty()
        if (targets.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRecordsLoading = true) }
            when (val res = repository.deleteRecordsSafely(account.id, targets.map { it.id })) {
                is AppResult.Success -> {
                    val summary = res.data
                    _uiState.update {
                        it.copy(
                            batchDeleteDraft = it.batchDeleteDraft.copy(previewMatches = null),
                            statusMessage = SchoolRunUiText.Resource(
                                R.string.schoolrun_delete_done_msg,
                                listOf(
                                    summary.deletedCount,
                                    summary.alreadyGoneCount,
                                    summary.skippedForeignCount,
                                ),
                            ),
                        )
                    }
                    refreshRecords(account.id)
                    refreshDashboardStatsOnly(account.id)
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isRecordsLoading = false,
                        statusMessage = SchoolRunUiText.Plain(res.error.message),
                    )
                }
            }
        }
    }

    fun rollbackBatch(batchId: String? = null, rollbackAll: Boolean = false) {
        val account = _uiState.value.selectedAccount ?: return
        if (_uiState.value.isLedgerBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLedgerBusy = true) }
            when (val res = repository.rollbackBatches(account.id, batchId = batchId, rollbackAll = rollbackAll)) {
                is AppResult.Success -> {
                    val summary = res.data
                    _uiState.update {
                        it.copy(
                            isLedgerBusy = false,
                            auditReport = null,
                            statusMessage = SchoolRunUiText.Resource(
                                R.string.schoolrun_delete_done_msg,
                                listOf(
                                    summary.deletedCount,
                                    summary.alreadyGoneCount,
                                    summary.skippedForeignCount,
                                ),
                            ),
                        )
                    }
                    refreshDashboardStatsOnly(account.id)
                    if (_uiState.value.selectedTab == SchoolRunHomeTab.RECORDS) {
                        refreshRecords(account.id)
                    }
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isLedgerBusy = false,
                        statusMessage = SchoolRunUiText.Plain(res.error.message),
                    )
                }
            }
        }
    }

    fun auditLedger() {
        runLedgerOperation(LedgerOperation.AUDIT)
    }

    fun runLedgerOperation(operation: LedgerOperation) {
        val account = _uiState.value.selectedAccount ?: return
        when (operation) {
            LedgerOperation.AUDIT -> executeAuditLedger(account.id)
            LedgerOperation.PRUNE -> executePruneLedger(account.id)
            LedgerOperation.ADOPT -> executeAdoptFromServer(account.id)
            LedgerOperation.FORGET -> executeForgetLedger(account.id)
        }
    }

    private fun executeAuditLedger(accountId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLedgerBusy = true) }
            when (val res = repository.auditLedger(accountId)) {
                is AppResult.Success -> _uiState.update {
                    it.copy(isLedgerBusy = false, auditReport = res.data)
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isLedgerBusy = false, statusMessage = SchoolRunUiText.Plain(res.error.message))
                }
            }
        }
    }

    private fun executePruneLedger(accountId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLedgerBusy = true) }
            when (val res = repository.pruneLedger(accountId)) {
                is AppResult.Success -> _uiState.update {
                    it.copy(
                        isLedgerBusy = false,
                        auditReport = res.data.auditAfter,
                        statusMessage = SchoolRunUiText.Resource(
                            R.string.schoolrun_ledger_pruned_msg,
                            listOf(res.data.removedEntriesCount),
                        ),
                    )
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isLedgerBusy = false, statusMessage = SchoolRunUiText.Plain(res.error.message))
                }
            }
        }
    }

    private fun executeAdoptFromServer(accountId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLedgerBusy = true) }
            when (val res = repository.adoptFromServer(accountId, applyToLedger = true)) {
                is AppResult.Success -> {
                    val group = res.data.group
                    val msg = if (group == null) {
                        SchoolRunUiText.Resource(R.string.schoolrun_ledger_adopt_none)
                    } else {
                        val distLabel = String.format(Locale.US, "%.0fm", group.distanceMeters)
                        val paceLabel = String.format(Locale.US, "%.2f", group.avgPace)
                        SchoolRunUiText.Resource(
                            R.string.schoolrun_ledger_adopt_found,
                            listOf(group.records.size, distLabel, paceLabel),
                        )
                    }
                    _uiState.update { it.copy(isLedgerBusy = false, statusMessage = msg) }
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isLedgerBusy = false, statusMessage = SchoolRunUiText.Plain(res.error.message))
                }
            }
        }
    }

    private fun executeForgetLedger(accountId: String) {
        viewModelScope.launch {
            repository.forgetLedger(accountId)
            _uiState.update {
                it.copy(
                    auditReport = null,
                    statusMessage = SchoolRunUiText.Resource(R.string.schoolrun_ledger_forgotten_msg),
                )
            }
        }
    }

    fun currentTimeMillis(): Long = timeProvider.currentTimeMillis()

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun rebindLedgerObserver(accountId: String?) {
        ledgerObserverJob?.cancel()
        if (accountId == null) {
            _uiState.update { it.copy(ledgerBatches = emptyList()) }
            return
        }
        ledgerObserverJob = viewModelScope.launch {
            repository.observeLedgerBatches(accountId).collect { batches ->
                _uiState.update { it.copy(ledgerBatches = batches) }
            }
        }
    }

    private fun refreshDashboard() {
        val account = _uiState.value.selectedAccount ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isDashboardLoading = true, dashboardError = null) }
            when (val res = repository.fetchDashboard(account.id)) {
                is AppResult.Success -> _uiState.update { state ->
                    val preview = buildPreview(res.data, state.simulationForm)
                    state.copy(
                        isDashboardLoading = false,
                        dashboard = res.data,
                        dashboardError = null,
                        previewTrack = preview,
                    )
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isDashboardLoading = false, dashboardError = res.error.message)
                }
            }
        }
    }

    private fun refreshDashboardStatsOnly(accountId: String) {
        viewModelScope.launch {
            val res = repository.fetchAllServerRecords(accountId)
            if (res is AppResult.Success) {
                _uiState.update { state ->
                    state.copy(
                        dashboard = state.dashboard?.copy(stats = res.data.stats),
                        serverTotalRunsFromStats = res.data.stats.totalRuns,
                    )
                }
            }
        }
    }

    private fun refreshRecords(accountId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(isRecordsLoading = true, recordsError = null) }
            when (val res = repository.fetchAllServerRecords(accountId)) {
                is AppResult.Success -> _uiState.update { state ->
                    state.copy(
                        isRecordsLoading = false,
                        serverRecords = res.data.records,
                        serverTotalRunsFromStats = res.data.stats.totalRuns,
                        recordsCountMismatch = res.data.countMismatchWarning,
                        recordsError = null,
                        dashboard = state.dashboard?.copy(stats = res.data.stats),
                    )
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isRecordsLoading = false, recordsError = res.error.message)
                }
            }
        }
    }

    private fun buildPreview(snapshot: SchoolRunDashboardSnapshot, form: SimulationFormState): SimulatedTrack? {
        val cps = snapshot.assignedCheckpoints.checkpoints.map { LatLngPointDto(it.latitude, it.longitude) }
        if (cps.isEmpty()) return null
        val plan = form.toPlanOrError().getOrDefault(SimulationUploadPlan())
        return runCatching {
            repository.generatePreviewTrack(
                checkpoints = cps,
                rules = snapshot.rules,
                plan = plan,
                requiredDistanceMeters = snapshot.assignedCheckpoints.requiredDistanceMeters,
            )
        }.getOrNull()
    }

    private fun parseOptionalLocalDate(raw: String): Result<LocalDate?> {
        val clean = raw.trim()
        if (clean.isEmpty()) return Result.success(null)
        return runCatching { LocalDate.parse(clean) }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { Result.failure(IllegalArgumentException("日期格式需为 YYYY-MM-DD")) },
        )
    }
}
