package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxChapter
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CourseDetailUiState(
    val courseName: String = "",
    val teacher: String = "",
    val chapters: List<CxChapter> = emptyList(),
    val selectedChapterIds: Set<String> = emptySet(),
    val enabledKinds: Set<String> = StudyPlanCoordinator.SUPPORTED_KINDS,
    val workSubmitMode: String = WorkSubmitMode.REVIEW,
    val isDiscovering: Boolean = false,
    val isCreatingPlan: Boolean = false,
    val statusMessage: String? = null,
) {
    val selectableChapterIds: Set<String>
        get() = chapters
            .filterNot { it.isGroup || it.closed }
            .map { it.chapterId }
            .filter { it.isNotBlank() }
            .toSet()

    val pendingTaskCount: Int
        get() = chapters
            .filterNot { it.isGroup || it.closed }
            .filter { selectedChapterIds.isEmpty() || it.chapterId in selectedChapterIds }
            .flatMap { it.attachments }
            .count { !it.passed && it.taskPointId.isNotBlank() && it.kind in enabledKinds }
}

@HiltViewModel(assistedFactory = CourseDetailViewModel.Factory::class)
class CourseDetailViewModel @AssistedInject constructor(
    @Assisted private val navKey: ChaoxingStudyNavKey.CourseDetail,
    private val planCoordinator: StudyPlanCoordinator,
    private val preferencesRepository: StudyPreferencesRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(navKey: ChaoxingStudyNavKey.CourseDetail): CourseDetailViewModel
    }

    private val selectedChapterIds = MutableStateFlow<Set<String>>(emptySet())
    private val enabledKinds = MutableStateFlow(StudyPlanCoordinator.SUPPORTED_KINDS)
    private val workSubmitMode = MutableStateFlow(WorkSubmitMode.REVIEW)
    private val isDiscovering = MutableStateFlow(false)
    private val isCreatingPlan = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)

    private val snapshotFlow = planCoordinator.observeCourseSnapshot(
        accountId = navKey.accountId,
        courseId = navKey.courseId,
        clazzId = navKey.clazzId,
    )

    private val selectionFlow = combine(
        selectedChapterIds,
        enabledKinds,
        workSubmitMode,
    ) { chapters, kinds, mode ->
        Triple(chapters, kinds, mode)
    }

    val uiState: StateFlow<CourseDetailUiState> = combine(
        snapshotFlow,
        selectionFlow,
        isDiscovering,
        isCreatingPlan,
        statusMessage,
    ) { snapshot, (selectedChapters, kinds, mode), discovering, creating, message ->
        val decoded = snapshot?.let { planCoordinator.decodeChapters(it.chaptersJson) }.orEmpty()
        CourseDetailUiState(
            courseName = snapshot?.title?.ifBlank { navKey.courseName } ?: navKey.courseName,
            teacher = snapshot?.teacher.orEmpty(),
            chapters = decoded,
            selectedChapterIds = selectedChapters,
            enabledKinds = kinds,
            workSubmitMode = mode,
            isDiscovering = discovering,
            isCreatingPlan = creating,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = CourseDetailUiState(courseName = navKey.courseName),
    )

    init {
        viewModelScope.launch {
            workSubmitMode.value = preferencesRepository.getCurrentSettings().defaultWorkSubmitMode
            val existing = snapshotFlow.first()
            if (existing == null || planCoordinator.decodeChapters(existing.chaptersJson).isEmpty()) {
                discoverCourse()
            }
        }
    }

    fun discoverCourse() {
        if (isDiscovering.value) return
        viewModelScope.launch {
            isDiscovering.value = true
            statusMessage.value = null
            val ref = CxCourseRef(
                courseId = navKey.courseId,
                classId = navKey.clazzId,
                cpi = navKey.cpi,
            )
            when (val res = planCoordinator.discoverCourse(navKey.accountId, ref)) {
                is AppResult.Success -> statusMessage.value = "已同步 ${res.data.chapters.size} 个目录节点"
                is AppResult.Failure -> statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
            isDiscovering.value = false
        }
    }

    fun toggleChapter(chapterId: String) {
        val current = selectedChapterIds.value.toMutableSet()
        if (!current.add(chapterId)) {
            current.remove(chapterId)
        }
        selectedChapterIds.value = current
    }

    fun selectAllChapters() {
        selectedChapterIds.value = uiState.value.selectableChapterIds
    }

    fun clearChapterSelection() {
        selectedChapterIds.value = emptySet()
    }

    fun toggleKind(kind: String) {
        val current = enabledKinds.value.toMutableSet()
        if (kind in current) {
            if (current.size > 1) current.remove(kind)
        } else {
            current.add(kind)
        }
        enabledKinds.value = current
    }

    fun setSubmitMode(mode: String) {
        workSubmitMode.value = mode
    }

    fun createAndStartPlan(onPlanCreated: (String) -> Unit) {
        if (isCreatingPlan.value) return
        viewModelScope.launch {
            isCreatingPlan.value = true
            statusMessage.value = null
            val ref = CxCourseRef(
                courseId = navKey.courseId,
                classId = navKey.clazzId,
                cpi = navKey.cpi,
            )
            val state = uiState.value
            val result = planCoordinator.createAndStartPlan(
                accountId = navKey.accountId,
                courseRef = ref,
                courseName = state.courseName,
                selectedChapterIds = state.selectedChapterIds,
                enabledKinds = state.enabledKinds,
                workSubmitMode = state.workSubmitMode,
            )
            when (result) {
                is AppResult.Success -> onPlanCreated(result.data.planId)
                is AppResult.Failure -> statusMessage.value = StudyNativeErrorCodec.decode(result.error.message).detail
            }
            isCreatingPlan.value = false
        }
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
