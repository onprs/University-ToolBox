package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.pocketuni.api.PocketUniNavKey
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityDetailDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityEvaluateDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityMemberDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityNoticeDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialFieldDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniJoinOutcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PocketUniDetailTab {
    OVERVIEW,
    NEWS,
    MEMBERS,
    EVALUATES,
}

data class PocketUniActivityDetailUiState(
    val activityId: Long,
    val fallbackTitle: String = "",
    val detail: PuActivityDetailDto? = null,
    val creditUnit: String = "",
    val subCategoryName: String = "",
    val categoryOrder: List<String> = emptyList(),
    val selectedTab: PocketUniDetailTab = PocketUniDetailTab.OVERVIEW,
    val notices: List<PuActivityNoticeDto> = emptyList(),
    val noticesPage: Int = 1,
    val noticesTotalPages: Int = 1,
    val members: List<PuActivityMemberDto> = emptyList(),
    val membersPage: Int = 1,
    val membersTotalPages: Int = 1,
    val evaluates: List<PuActivityEvaluateDto> = emptyList(),
    val evaluatesPage: Int = 1,
    val evaluatesTotalPages: Int = 1,
    val isLoading: Boolean = false,
    val isSubmittingAction: Boolean = false,
    val isLoadingTabData: Boolean = false,
    val loadError: PocketUniUiText? = null,
    val pendingMaterialFields: List<PuJoinMaterialFieldDto>? = null,
    val materialValidationError: PocketUniUiText? = null,
    val statusMessage: PocketUniUiText? = null,
) {
    val hasMoreNotices: Boolean get() = noticesPage < noticesTotalPages
    val hasMoreMembers: Boolean get() = membersPage < membersTotalPages
    val hasMoreEvaluates: Boolean get() = evaluatesPage < evaluatesTotalPages
}

@HiltViewModel(assistedFactory = PocketUniActivityDetailViewModel.Factory::class)
class PocketUniActivityDetailViewModel @AssistedInject constructor(
    @Assisted private val navKey: PocketUniNavKey.ActivityDetail,
    private val activityRepository: PocketUniActivityRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(navKey: PocketUniNavKey.ActivityDetail): PocketUniActivityDetailViewModel
    }

    private val mutableUiState = MutableStateFlow(
        PocketUniActivityDetailUiState(
            activityId = navKey.activityId,
            fallbackTitle = navKey.activityTitle,
        ),
    )
    val uiState: StateFlow<PocketUniActivityDetailUiState> = mutableUiState.asStateFlow()

    private var refreshJob: Job? = null
    private var tabLoadJob: Job? = null

    init {
        viewModelScope.launch {
            val unit = activityRepository.getCreditName(navKey.accountId)
            val order = activityRepository.categoryCache.getCategoryOrder(navKey.accountId)
            mutableUiState.update { it.copy(creditUnit = unit, categoryOrder = order) }
            if (order.isEmpty()) {
                if (activityRepository.getActivityFilters(navKey.accountId) is AppResult.Success) {
                    val freshOrder = activityRepository.categoryCache.getCategoryOrder(navKey.accountId)
                    mutableUiState.update { cur ->
                        val refreshedSub = cur.detail?.baseInfo?.subCategoryId?.let { subId ->
                            activityRepository.categoryCache.resolveSubCategoryName(navKey.accountId, subId)
                        }.orEmpty()
                        cur.copy(
                            categoryOrder = freshOrder.ifEmpty { cur.categoryOrder },
                            subCategoryName = refreshedSub.ifBlank { cur.subCategoryName },
                        )
                    }
                }
            }
        }
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoading = true, loadError = null) }
            when (val res = activityRepository.getActivityDetail(navKey.accountId, navKey.activityId)) {
                is AppResult.Success -> {
                    val subName = activityRepository.categoryCache.resolveSubCategoryName(
                        navKey.accountId,
                        res.data.baseInfo.subCategoryId,
                    )
                    val order = activityRepository.categoryCache.getCategoryOrder(navKey.accountId)
                    mutableUiState.update {
                        it.copy(
                            detail = res.data,
                            subCategoryName = subName,
                            categoryOrder = order.ifEmpty { it.categoryOrder },
                            isLoading = false,
                            loadError = null,
                        )
                    }
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isLoading = false, loadError = res.error.toUiText())
                }
            }
        }
    }

    fun selectTab(tab: PocketUniDetailTab) {
        tabLoadJob?.cancel()
        mutableUiState.update { it.copy(selectedTab = tab, isLoadingTabData = false) }
        when (tab) {
            PocketUniDetailTab.OVERVIEW -> Unit
            PocketUniDetailTab.NEWS -> loadNotices(resetPage = true)
            PocketUniDetailTab.MEMBERS -> loadMembers(resetPage = true)
            PocketUniDetailTab.EVALUATES -> loadEvaluates(resetPage = true)
        }
    }

    fun loadMoreTabData() {
        val state = mutableUiState.value
        if (state.isLoadingTabData) return
        when (state.selectedTab) {
            PocketUniDetailTab.OVERVIEW -> Unit
            PocketUniDetailTab.NEWS -> if (state.hasMoreNotices) loadNotices(resetPage = false)
            PocketUniDetailTab.MEMBERS -> if (state.hasMoreMembers) loadMembers(resetPage = false)
            PocketUniDetailTab.EVALUATES -> if (state.hasMoreEvaluates) loadEvaluates(resetPage = false)
        }
    }

    fun joinActivity() {
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true) }
            when (val outcome = activityRepository.joinActivity(navKey.accountId, navKey.activityId)) {
                is PocketUniJoinOutcome.Success -> {
                    val msg = outcome.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(R.string.pocketuni_msg_join_success)
                    mutableUiState.update { it.copy(isSubmittingAction = false, statusMessage = msg) }
                    refresh()
                }
                is PocketUniJoinOutcome.MaterialsRequired -> {
                    mutableUiState.update {
                        it.copy(
                            isSubmittingAction = false,
                            pendingMaterialFields = outcome.fields,
                            materialValidationError = null,
                        )
                    }
                }
                is PocketUniJoinOutcome.Failure -> {
                    mutableUiState.update {
                        it.copy(isSubmittingAction = false, statusMessage = outcome.error.toUiText())
                    }
                }
            }
        }
    }

    fun submitMaterialsAndJoin(fieldInputs: Map<Long, String>) {
        val fields = mutableUiState.value.pendingMaterialFields ?: return
        val answers = when (val validation = PocketUniMaterialValidator.validateAndBuildAnswers(fields, fieldInputs)) {
            is PocketUniMaterialValidationResult.Invalid -> {
                mutableUiState.update { it.copy(materialValidationError = validation.message) }
                return
            }
            is PocketUniMaterialValidationResult.Valid -> validation.answers
        }
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true, materialValidationError = null) }
            when (val outcome = activityRepository.joinActivity(navKey.accountId, navKey.activityId, answers)) {
                is PocketUniJoinOutcome.Success -> {
                    val msg = outcome.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(R.string.pocketuni_msg_join_success)
                    mutableUiState.update {
                        it.copy(
                            isSubmittingAction = false,
                            pendingMaterialFields = null,
                            materialValidationError = null,
                            statusMessage = msg,
                        )
                    }
                    refresh()
                }
                is PocketUniJoinOutcome.MaterialsRequired -> mutableUiState.update {
                    it.copy(
                        isSubmittingAction = false,
                        pendingMaterialFields = outcome.fields,
                        materialValidationError = PocketUniUiText.Resource(
                            R.string.pocketuni_error_materials_incomplete,
                        ),
                    )
                }
                is PocketUniJoinOutcome.Failure -> mutableUiState.update {
                    it.copy(isSubmittingAction = false, materialValidationError = outcome.error.toUiText())
                }
            }
        }
    }

    fun clearMaterialValidationError() {
        mutableUiState.update { it.copy(materialValidationError = null) }
    }

    fun dismissMaterialsDialog() {
        mutableUiState.update { it.copy(pendingMaterialFields = null, materialValidationError = null) }
    }

    fun cancelJoin() {
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true) }
            when (val res = activityRepository.cancelJoin(navKey.accountId, navKey.activityId)) {
                is AppResult.Success -> {
                    val msg = res.data.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(R.string.pocketuni_msg_cancel_success)
                    mutableUiState.update { it.copy(isSubmittingAction = false, statusMessage = msg) }
                    refresh()
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isSubmittingAction = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun cancelJoinWithReason(reason: String) {
        if (reason.isBlank()) {
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_error_cancel_reason_required))
            }
            return
        }
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true) }
            when (val res = activityRepository.cancelJoinApplication(navKey.accountId, navKey.activityId, reason)) {
                is AppResult.Success -> {
                    val msg = res.data.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(R.string.pocketuni_msg_cancel_apply_submitted)
                    mutableUiState.update { it.copy(isSubmittingAction = false, statusMessage = msg) }
                    refresh()
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isSubmittingAction = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun toggleCollect() {
        val currentDetail = mutableUiState.value.detail ?: return
        val nextCollect = !currentDetail.isCollected
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true) }
            when (val res = activityRepository.setCollected(navKey.accountId, navKey.activityId, nextCollect)) {
                is AppResult.Success -> {
                    val fallbackRes = if (nextCollect) {
                        R.string.pocketuni_msg_collected
                    } else {
                        R.string.pocketuni_msg_uncollected
                    }
                    val msg = res.data.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(fallbackRes)
                    mutableUiState.update { it.copy(isSubmittingAction = false, statusMessage = msg) }
                    refresh()
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isSubmittingAction = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun submitEvaluate(star: Double, content: String) {
        if (content.isBlank()) {
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_error_evaluate_content_required))
            }
            return
        }
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmittingAction = true) }
            when (val res = activityRepository.submitEvaluate(navKey.accountId, navKey.activityId, star, content)) {
                is AppResult.Success -> {
                    val msg = res.data.message.takeIf { it.isNotBlank() }?.let(PocketUniUiText::Dynamic)
                        ?: PocketUniUiText.Resource(R.string.pocketuni_msg_evaluate_submitted)
                    mutableUiState.update { it.copy(isSubmittingAction = false, statusMessage = msg) }
                    if (mutableUiState.value.selectedTab == PocketUniDetailTab.EVALUATES) {
                        loadEvaluates(resetPage = true)
                    }
                    refresh()
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isSubmittingAction = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun clearMessage() {
        mutableUiState.update { it.copy(statusMessage = null) }
    }

    private fun loadNotices(resetPage: Boolean) {
        val nextPage = if (resetPage) 1 else mutableUiState.value.noticesPage + 1
        tabLoadJob?.cancel()
        tabLoadJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingTabData = true) }
            when (val res = activityRepository.listActivityNews(navKey.accountId, navKey.activityId, page = nextPage)) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.NEWS) return@update cur
                    val merged = (if (resetPage) res.data.list else cur.notices + res.data.list)
                        .distinctBy { if (it.id > 0L) it.id else "${it.title}_${it.createdAt}".hashCode().toLong() }
                    cur.copy(
                        notices = merged,
                        noticesPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                        noticesTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                        isLoadingTabData = false,
                    )
                }
                is AppResult.Failure -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.NEWS) return@update cur
                    cur.copy(isLoadingTabData = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    private fun loadMembers(resetPage: Boolean) {
        val nextPage = if (resetPage) 1 else mutableUiState.value.membersPage + 1
        tabLoadJob?.cancel()
        tabLoadJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingTabData = true) }
            val res = activityRepository.listActivityMembers(navKey.accountId, navKey.activityId, page = nextPage)
            when (res) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.MEMBERS) return@update cur
                    val merged = (if (resetPage) res.data.list else cur.members + res.data.list)
                        .distinctBy { "${it.id}_${it.uid}_${it.realname}" }
                    cur.copy(
                        members = merged,
                        membersPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                        membersTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                        isLoadingTabData = false,
                    )
                }
                is AppResult.Failure -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.MEMBERS) return@update cur
                    cur.copy(isLoadingTabData = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    private fun loadEvaluates(resetPage: Boolean) {
        val nextPage = if (resetPage) 1 else mutableUiState.value.evaluatesPage + 1
        tabLoadJob?.cancel()
        tabLoadJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingTabData = true) }
            val res = activityRepository.listActivityEvaluates(navKey.accountId, navKey.activityId, page = nextPage)
            when (res) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.EVALUATES) return@update cur
                    val merged = (if (resetPage) res.data.list else cur.evaluates + res.data.list)
                        .distinctBy { item ->
                            if (item.id > 0L) {
                                item.id.toString()
                            } else {
                                "${item.realname}_${item.createdAt}_${item.content}"
                            }
                        }
                    cur.copy(
                        evaluates = merged,
                        evaluatesPage = res.data.pageInfo.page.coerceAtLeast(nextPage),
                        evaluatesTotalPages = res.data.pageInfo.total.coerceAtLeast(1),
                        isLoadingTabData = false,
                    )
                }
                is AppResult.Failure -> mutableUiState.update { cur ->
                    if (cur.selectedTab != PocketUniDetailTab.EVALUATES) return@update cur
                    cur.copy(isLoadingTabData = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }
}
