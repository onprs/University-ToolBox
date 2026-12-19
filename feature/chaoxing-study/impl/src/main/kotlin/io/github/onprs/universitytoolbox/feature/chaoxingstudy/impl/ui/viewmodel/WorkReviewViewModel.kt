package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyWorkDraftEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyWorkCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class WorkDraftDisplayItem(val entity: StudyWorkDraftEntity, val mappedValues: List<String>)

data class WorkReviewUiState(
    val task: StudyTaskEntity? = null,
    val drafts: List<WorkDraftDisplayItem> = emptyList(),
    val busyDraftId: String? = null,
    val isSubmitting: Boolean = false,
    val isVerifying: Boolean = false,
    val statusMessage: String? = null,
) {
    val unresolvedCount: Int
        get() = drafts.count { it.mappedValues.isEmpty() || it.entity.errorDetail.isNotBlank() }

    val canSubmit: Boolean
        get() = task != null &&
            task.status != StudyTaskStatus.SUBMISSION_UNKNOWN &&
            task.status != StudyTaskStatus.COMPLETED &&
            drafts.isNotEmpty() &&
            unresolvedCount == 0 &&
            !isSubmitting
}

@HiltViewModel(assistedFactory = WorkReviewViewModel.Factory::class)
class WorkReviewViewModel @AssistedInject constructor(
    @Assisted private val navKey: ChaoxingStudyNavKey.WorkReview,
    private val workCoordinator: StudyWorkCoordinator,
    private val planCoordinator: StudyPlanCoordinator,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(navKey: ChaoxingStudyNavKey.WorkReview): WorkReviewViewModel
    }

    private val busyDraftId = MutableStateFlow<String?>(null)
    private val isSubmitting = MutableStateFlow(false)
    private val isVerifying = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)

    private val contentFlow = combine(
        workCoordinator.observeTask(navKey.taskId),
        workCoordinator.observeDrafts(navKey.taskId),
    ) { task, drafts ->
        task to drafts.map { entity ->
            WorkDraftDisplayItem(
                entity = entity,
                mappedValues = workCoordinator.decodeMappedValues(entity.mappedValuesJson),
            )
        }
    }

    val uiState: StateFlow<WorkReviewUiState> = combine(
        contentFlow,
        busyDraftId,
        isSubmitting,
        isVerifying,
        statusMessage,
    ) { (task, drafts), busyId, submitting, verifying, message ->
        WorkReviewUiState(
            task = task,
            drafts = drafts,
            busyDraftId = busyId,
            isSubmitting = submitting,
            isVerifying = verifying,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = WorkReviewUiState(),
    )

    fun requeryQuestion(draftId: String) {
        if (busyDraftId.value != null) return
        viewModelScope.launch {
            busyDraftId.value = draftId
            statusMessage.value = null
            when (val res = workCoordinator.requeryDraftQuestion(draftId)) {
                is AppResult.Success -> statusMessage.value = "已清除缓存并重新查询答案"
                is AppResult.Failure -> statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
            busyDraftId.value = null
        }
    }

    fun updateManualAnswer(draftId: String, rawInput: String) {
        viewModelScope.launch {
            when (val res = workCoordinator.updateDraftManualAnswer(draftId, rawInput)) {
                is AppResult.Success -> {
                    val err = res.data.errorDetail
                    statusMessage.value = if (err.isBlank()) "已更新答案映射" else err
                }

                is AppResult.Failure -> {
                    statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                }
            }
        }
    }

    fun submitWork() {
        if (isSubmitting.value) return
        viewModelScope.launch {
            isSubmitting.value = true
            statusMessage.value = null
            when (val res = planCoordinator.submitReviewedWork(navKey.taskId)) {
                is AppResult.Success -> {
                    statusMessage.value = if (res.data == StudyTaskStatus.SUBMISSION_UNKNOWN) {
                        "提交响应未确认，请点击核验状态确认结果"
                    } else {
                        "测验已提交并完成平台核验"
                    }
                }

                is AppResult.Failure -> {
                    statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                }
            }
            isSubmitting.value = false
        }
    }

    fun verifyTaskStatus() {
        if (isVerifying.value) return
        viewModelScope.launch {
            isVerifying.value = true
            when (val res = planCoordinator.verifyTaskStatus(navKey.taskId)) {
                is AppResult.Success -> {
                    statusMessage.value = if (res.data) "平台核验已确认完成" else "平台尚未显示该测验已通过"
                }

                is AppResult.Failure -> {
                    statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                }
            }
            isVerifying.value = false
        }
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
