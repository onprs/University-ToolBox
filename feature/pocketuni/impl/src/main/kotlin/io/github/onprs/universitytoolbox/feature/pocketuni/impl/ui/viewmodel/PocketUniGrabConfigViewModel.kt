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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListQueryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuGrabJobParamsDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialFieldDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMaterialAnswerDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class PocketUniGrabMode {
    BY_IDS,
    BY_FILTER,
}

data class PocketUniGrabConfigUiState(
    val mode: PocketUniGrabMode = PocketUniGrabMode.BY_IDS,
    val taskName: String = "",
    val activityIdsInput: String = "",
    val includeKeywordsInput: String = "",
    val excludeKeywordsInput: String = "",
    val pollIntervalMsInput: String = "1000",
    val retryIntervalMsInput: String = "100",
    val retryWindowMsInput: String = "5000",
    val preStartMsInput: String = "100",
    val maxAttemptsInput: String = "0",
    val syncTime: Boolean = true,
    val dryRun: Boolean = false,
    val once: Boolean = false,
    val loadedMaterialActivityId: Long? = null,
    val materialFields: List<PuJoinMaterialFieldDto> = emptyList(),
    val materialInputs: Map<Long, String> = emptyMap(),
    val isSubmitting: Boolean = false,
    val statusMessage: PocketUniUiText? = null,
)

@HiltViewModel(assistedFactory = PocketUniGrabConfigViewModel.Factory::class)
class PocketUniGrabConfigViewModel @AssistedInject constructor(
    @Assisted private val navKey: PocketUniNavKey.GrabConfig,
    private val activityRepository: PocketUniActivityRepository,
    private val grabCoordinator: PocketUniGrabCoordinator,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(navKey: PocketUniNavKey.GrabConfig): PocketUniGrabConfigViewModel
    }

    private val mutableUiState = MutableStateFlow(
        PocketUniGrabConfigUiState(
            mode = if (navKey.initialActivityId != null) PocketUniGrabMode.BY_IDS else PocketUniGrabMode.BY_FILTER,
            taskName = navKey.initialActivityTitle,
            activityIdsInput = navKey.initialActivityId?.toString().orEmpty(),
        ),
    )
    val uiState: StateFlow<PocketUniGrabConfigUiState> = mutableUiState.asStateFlow()

    private var materialsLoadJob: Job? = null

    init {
        val initialId = navKey.initialActivityId
        if (initialId != null && initialId > 0L) {
            loadMaterialsForActivity(initialId, debounceMs = 0L)
        }
    }

    fun selectMode(mode: PocketUniGrabMode) {
        if (mutableUiState.value.mode == mode) return
        if (mode == PocketUniGrabMode.BY_FILTER) {
            clearMaterials()
            mutableUiState.update { it.copy(mode = mode) }
        } else {
            mutableUiState.update { it.copy(mode = mode) }
            syncMaterialsForCurrentIds(mutableUiState.value.activityIdsInput)
        }
    }

    fun updateActivityIdsInput(input: String) {
        mutableUiState.update { it.copy(activityIdsInput = input) }
        if (mutableUiState.value.mode == PocketUniGrabMode.BY_IDS) {
            syncMaterialsForCurrentIds(input)
        }
    }

    fun updateState(transform: (PocketUniGrabConfigUiState) -> PocketUniGrabConfigUiState) {
        mutableUiState.update(transform)
    }

    fun updateMaterialInput(fieldId: Long, value: String) {
        mutableUiState.update { cur ->
            cur.copy(materialInputs = cur.materialInputs + (fieldId to value))
        }
    }

    fun submit(onStarted: () -> Unit) {
        val state = mutableUiState.value
        val parsedIds = parseActivityIds(state.activityIdsInput)
        if (state.mode == PocketUniGrabMode.BY_IDS && parsedIds.isEmpty()) {
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_error_invalid_activity_ids))
            }
            return
        }
        val answers = resolveValidatedMaterialAnswers(state, parsedIds) ?: return
        val params = buildGrabParams(state, parsedIds, answers)
        viewModelScope.launch {
            mutableUiState.update { it.copy(isSubmitting = true, statusMessage = null) }
            when (val res = grabCoordinator.startGrabTask(navKey.accountId, state.taskName, params)) {
                is AppResult.Success -> {
                    mutableUiState.update { it.copy(isSubmitting = false) }
                    onStarted()
                }
                is AppResult.Failure -> mutableUiState.update {
                    it.copy(isSubmitting = false, statusMessage = res.error.toUiText())
                }
            }
        }
    }

    fun clearMessage() {
        mutableUiState.update { it.copy(statusMessage = null) }
    }

    private fun resolveValidatedMaterialAnswers(
        state: PocketUniGrabConfigUiState,
        parsedIds: List<Long>,
    ): List<PuMaterialAnswerDto>? {
        val matchesLoaded = state.mode == PocketUniGrabMode.BY_IDS &&
            parsedIds.size == 1 &&
            parsedIds.first() == state.loadedMaterialActivityId &&
            state.materialFields.isNotEmpty()
        if (!matchesLoaded) return emptyList()
        return when (
            val validation = PocketUniMaterialValidator.validateAndBuildAnswers(
                state.materialFields,
                state.materialInputs,
            )
        ) {
            is PocketUniMaterialValidationResult.Valid -> validation.answers
            is PocketUniMaterialValidationResult.Invalid -> {
                mutableUiState.update { it.copy(statusMessage = validation.message) }
                null
            }
        }
    }

    private fun syncMaterialsForCurrentIds(input: String) {
        val parsedIds = parseActivityIds(input)
        val singleTarget = parsedIds.singleOrNull()
        if (singleTarget == null) {
            clearMaterials()
        } else if (singleTarget != mutableUiState.value.loadedMaterialActivityId) {
            clearMaterials()
            loadMaterialsForActivity(singleTarget, debounceMs = MATERIAL_LOAD_DEBOUNCE_MS)
        }
    }

    private fun clearMaterials() {
        materialsLoadJob?.cancel()
        mutableUiState.update {
            it.copy(
                loadedMaterialActivityId = null,
                materialFields = emptyList(),
                materialInputs = emptyMap(),
            )
        }
    }

    private fun loadMaterialsForActivity(activityId: Long, debounceMs: Long) {
        materialsLoadJob?.cancel()
        materialsLoadJob = viewModelScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            when (val res = activityRepository.getJoinMaterials(navKey.accountId, activityId)) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    val stillMatches = cur.mode == PocketUniGrabMode.BY_IDS &&
                        parseActivityIds(cur.activityIdsInput) == listOf(activityId)
                    if (!stillMatches) return@update cur
                    cur.copy(
                        loadedMaterialActivityId = activityId,
                        materialFields = res.data,
                        materialInputs = emptyMap(),
                    )
                }
                is AppResult.Failure -> Unit
            }
        }
    }

    private fun buildGrabParams(
        state: PocketUniGrabConfigUiState,
        parsedIds: List<Long>,
        answers: List<PuMaterialAnswerDto>,
    ): PuGrabJobParamsDto {
        val includeKeywords = parseKeywords(state.includeKeywordsInput)
        val excludeKeywords = parseKeywords(state.excludeKeywordsInput)
        return PuGrabJobParamsDto(
            ids = if (state.mode == PocketUniGrabMode.BY_IDS) parsedIds else emptyList(),
            query = PuActivityListQueryDto(
                page = 1,
                limit = DEFAULT_MONITOR_LIMIT,
                sort = 0,
                status = 0,
            ),
            titleContains = if (state.mode == PocketUniGrabMode.BY_FILTER) includeKeywords else emptyList(),
            excludeTitleContains = if (state.mode == PocketUniGrabMode.BY_FILTER) excludeKeywords else emptyList(),
            pollIntervalMs = state.pollIntervalMsInput.toLongOrNull()
                ?.coerceAtLeast(MIN_POLL_MS) ?: DEFAULT_POLL_MS,
            retryIntervalMs = state.retryIntervalMsInput.toLongOrNull()
                ?.coerceAtLeast(MIN_RETRY_MS) ?: DEFAULT_RETRY_MS,
            retryWindowMs = state.retryWindowMsInput.toLongOrNull()
                ?.coerceAtLeast(MIN_WINDOW_MS) ?: DEFAULT_WINDOW_MS,
            maxAttempts = state.maxAttemptsInput.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            preStartMs = state.preStartMsInput.toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
            syncTime = state.syncTime,
            dryRun = state.dryRun,
            once = state.once,
            materialAnswers = answers,
        )
    }

    private fun parseActivityIds(input: String): List<Long> = input
        .split(',', '，', '\n', ' ', '\t', ';', '；')
        .mapNotNull { it.trim().toLongOrNull()?.takeIf { id -> id > 0L } }
        .distinct()

    private fun parseKeywords(input: String): List<String> = input
        .split(',', '，', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    private companion object {
        const val MATERIAL_LOAD_DEBOUNCE_MS = 300L
        const val DEFAULT_MONITOR_LIMIT = 50
        const val MIN_POLL_MS = 200L
        const val DEFAULT_POLL_MS = 1_000L
        const val MIN_RETRY_MS = 50L
        const val DEFAULT_RETRY_MS = 100L
        const val MIN_WINDOW_MS = 500L
        const val DEFAULT_WINDOW_MS = 5_000L
    }
}
