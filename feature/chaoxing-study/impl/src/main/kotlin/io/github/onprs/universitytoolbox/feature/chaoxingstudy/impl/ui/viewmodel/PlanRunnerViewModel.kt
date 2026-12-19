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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PlanRunnerUiState(
    val plan: StudyPlanEntity? = null,
    val tasks: List<StudyTaskEntity> = emptyList(),
    val logs: List<StudyRunLogEntity> = emptyList(),
    val settings: StudyRuntimeSettings = StudyRuntimeSettings(),
    val pausedBySystemTimeout: Boolean = false,
    val verifyingTaskId: String? = null,
    val statusMessage: String? = null,
)

@HiltViewModel(assistedFactory = PlanRunnerViewModel.Factory::class)
class PlanRunnerViewModel @AssistedInject constructor(
    @Assisted private val navKey: ChaoxingStudyNavKey.PlanRunner,
    private val planCoordinator: StudyPlanCoordinator,
    private val preferencesRepository: StudyPreferencesRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(navKey: ChaoxingStudyNavKey.PlanRunner): PlanRunnerViewModel
    }

    private val verifyingTaskId = MutableStateFlow<String?>(null)
    private val statusMessage = MutableStateFlow<String?>(null)

    private val coreFlow = combine(
        planCoordinator.observePlan(navKey.planId),
        planCoordinator.observeTasks(navKey.planId),
        planCoordinator.observeLogs(navKey.planId),
        preferencesRepository.settings,
    ) { plan, tasks, logs, settings ->
        PlanRunnerUiState(
            plan = plan,
            tasks = tasks,
            logs = logs,
            settings = settings,
        )
    }

    val uiState: StateFlow<PlanRunnerUiState> = combine(
        coreFlow,
        planCoordinator.serviceStatus,
        verifyingTaskId,
        statusMessage,
    ) { base, serviceStatus, verifying, message ->
        base.copy(
            pausedBySystemTimeout = serviceStatus.pausedBySystemTimeout,
            verifyingTaskId = verifying,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = PlanRunnerUiState(),
    )

    fun pausePlan() {
        viewModelScope.launch {
            planCoordinator.pausePlan(navKey.planId)
        }
    }

    fun resumePlan() {
        viewModelScope.launch {
            val res = planCoordinator.resumePlan(navKey.planId)
            if (res is AppResult.Failure) {
                statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
        }
    }

    fun stopPlan() {
        viewModelScope.launch {
            planCoordinator.stopPlan(navKey.planId)
        }
    }

    fun verifyTask(taskId: String) {
        if (verifyingTaskId.value != null) return
        viewModelScope.launch {
            verifyingTaskId.value = taskId
            when (val res = planCoordinator.verifyTaskStatus(taskId)) {
                is AppResult.Success -> {
                    statusMessage.value = if (res.data) {
                        "平台核验已确认通过"
                    } else {
                        "平台核验尚未显示通过"
                    }
                }

                is AppResult.Failure -> {
                    statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
                }
            }
            verifyingTaskId.value = null
        }
    }

    fun updatePacing(globalConcurrency: Int, perAccountConcurrency: Int, tikuConcurrency: Int, intervalMs: Long) {
        viewModelScope.launch {
            val current = uiState.value.settings
            val updated = current.copy(
                globalConcurrency = globalConcurrency,
                perAccountConcurrency = perAccountConcurrency,
                tikuConcurrency = tikuConcurrency,
                requestIntervalMs = intervalMs,
            )
            when (val res = planCoordinator.updateRuntimeSettings(updated)) {
                is AppResult.Success -> statusMessage.value = "并发与间隔参数已实时生效"
                is AppResult.Failure -> statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
        }
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
