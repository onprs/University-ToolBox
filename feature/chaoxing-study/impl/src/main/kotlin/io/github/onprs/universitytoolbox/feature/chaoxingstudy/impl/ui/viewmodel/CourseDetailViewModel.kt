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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseSnapshot
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CourseDetailUiState(
    val courseName: String = "",
    val teacher: String = "",
    val chapters: List<CxChapter> = emptyList(),
    val selectedChapterIds: Set<String> = emptySet(),
    val enabledKinds: Set<String> = StudyPlanCoordinator.SUPPORTED_KINDS,
    val workSubmitMode: String = WorkSubmitMode.REVIEW,
    val isInitializing: Boolean = false,
    val isDiscovering: Boolean = false,
    val isCreatingPlan: Boolean = false,
    val hasSyncedChapters: Boolean = false,
    val discoverError: String? = null,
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
    private val syncState = MutableStateFlow(CourseDetailSyncState())
    private var discoverJob: Job? = null

    private val snapshotFlow = planCoordinator.observeCourseSnapshot(
        accountId = navKey.accountId,
        courseId = navKey.courseId,
        clazzId = navKey.clazzId,
    )

    private val observedSnapshotFlow = snapshotFlow
        .onEach { snapshot ->
            syncState.update { current ->
                val nextPending = current.pendingDiscovered?.takeIf { pending ->
                    shouldUsePendingDiscovered(snapshot, pending)
                }
                current.copy(
                    lastObserved = ObservedSnapshot.Value(snapshot),
                    pendingDiscovered = nextPending,
                )
            }
        }
        .onCompletion {
            syncState.update { it.copy(lastObserved = ObservedSnapshot.Unset) }
        }

    private val selectionFlow = combine(
        selectedChapterIds,
        enabledKinds,
        workSubmitMode,
    ) { chapters, kinds, mode ->
        Triple(chapters, kinds, mode)
    }

    val uiState: StateFlow<CourseDetailUiState> = combine(
        observedSnapshotFlow,
        selectionFlow,
        syncState,
    ) { snapshot, (selectedChapters, kinds, mode), sync ->
        val decoded = snapshot?.let { planCoordinator.decodeChapters(it.chaptersJson) }.orEmpty()
        val pending = sync.pendingDiscovered
        val usePending = shouldUsePendingDiscovered(snapshot, pending)
        val effectiveChapters = if (usePending && pending != null) pending.snapshot.chapters else decoded
        val effectiveTitle = if (usePending && pending != null) {
            pending.snapshot.title.ifBlank { snapshot?.title.orEmpty() }.ifBlank { navKey.courseName }
        } else {
            snapshot?.title?.ifBlank { navKey.courseName } ?: navKey.courseName
        }
        val effectiveTeacher = if (usePending && pending != null) {
            pending.snapshot.teacher.ifBlank { snapshot?.teacher.orEmpty() }
        } else {
            snapshot?.teacher.orEmpty()
        }
        val selectableIds = effectiveChapters
            .filterNot { it.isGroup || it.closed }
            .map { it.chapterId }
            .filter { it.isNotBlank() }
            .toSet()
        CourseDetailUiState(
            courseName = effectiveTitle,
            teacher = effectiveTeacher,
            chapters = effectiveChapters,
            selectedChapterIds = selectedChapters.intersect(selectableIds),
            enabledKinds = kinds,
            workSubmitMode = mode,
            isInitializing = sync.isInitializing,
            isDiscovering = sync.isDiscovering,
            isCreatingPlan = sync.isCreatingPlan,
            hasSyncedChapters = sync.hasSyncedChapters || effectiveChapters.isNotEmpty(),
            discoverError = sync.discoverError,
            statusMessage = sync.statusMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = CourseDetailUiState(courseName = navKey.courseName, isInitializing = true),
    )

    init {
        viewModelScope.launch {
            try {
                workSubmitMode.value = preferencesRepository.getCurrentSettings().defaultWorkSubmitMode
                val existing = planCoordinator.getCourseSnapshot(navKey.accountId, navKey.courseId, navKey.clazzId)
                if (existing == null || planCoordinator.decodeChapters(existing.chaptersJson).isEmpty()) {
                    discoverCourse()
                } else {
                    syncState.update { it.copy(hasSyncedChapters = true) }
                }
            } finally {
                syncState.update { it.copy(isInitializing = false) }
            }
        }
    }

    fun discoverCourse() {
        if (discoverJob?.isActive == true) return
        syncState.update { it.copy(isDiscovering = true, discoverError = null, statusMessage = null) }
        discoverJob = viewModelScope.launch {
            try {
                val baseline = planCoordinator.getCourseSnapshot(navKey.accountId, navKey.courseId, navKey.clazzId)
                val ref = CxCourseRef(
                    courseId = navKey.courseId,
                    classId = navKey.clazzId,
                    cpi = navKey.cpi,
                )
                when (val res = planCoordinator.discoverCourse(navKey.accountId, ref)) {
                    is AppResult.Success -> {
                        val validIds = res.data.chapters
                            .filterNot { it.isGroup || it.closed }
                            .map { it.chapterId }
                            .filter { it.isNotBlank() }
                            .toSet()
                        selectedChapterIds.value = selectedChapterIds.value.intersect(validIds)
                        val persisted = planCoordinator.getCourseSnapshot(
                            accountId = navKey.accountId,
                            courseId = navKey.courseId,
                            clazzId = navKey.clazzId,
                        )
                        val candidatePending = persisted?.let { row ->
                            PendingDiscoveredSnapshot(
                                snapshot = res.data,
                                baselineHadRow = baseline != null,
                                persistedSyncedAtMs = row.syncedAtMs,
                                persistedChaptersJson = row.chaptersJson,
                                persistedTitle = row.title,
                                persistedTeacher = row.teacher,
                            )
                        }
                        syncState.update { current ->
                            val effectivePending = candidatePending?.takeIf { candidate ->
                                val observed = current.lastObserved
                                observed !is ObservedSnapshot.Value ||
                                    shouldUsePendingDiscovered(observed.entity, candidate)
                            }
                            current.copy(
                                isDiscovering = false,
                                hasSyncedChapters = true,
                                discoverError = null,
                                statusMessage = "已同步 ${res.data.chapters.size} 个目录节点",
                                pendingDiscovered = effectivePending,
                            )
                        }
                    }

                    is AppResult.Failure -> {
                        val detail = StudyNativeErrorCodec.decode(res.error.message).detail
                        syncState.update {
                            it.copy(
                                isDiscovering = false,
                                discoverError = detail,
                                statusMessage = detail,
                            )
                        }
                    }
                }
            } finally {
                syncState.update { if (it.isDiscovering) it.copy(isDiscovering = false) else it }
            }
        }
    }

    fun toggleChapter(chapterId: String) {
        if (chapterId !in uiState.value.selectableChapterIds) return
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
        if (syncState.value.isCreatingPlan) return
        viewModelScope.launch {
            syncState.update { it.copy(isCreatingPlan = true, statusMessage = null) }
            try {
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
                    is AppResult.Failure -> {
                        val detail = StudyNativeErrorCodec.decode(result.error.message).detail
                        syncState.update { it.copy(statusMessage = detail) }
                    }
                }
            } finally {
                syncState.update { it.copy(isCreatingPlan = false) }
            }
        }
    }

    fun clearMessage() {
        syncState.update { it.copy(statusMessage = null) }
    }

    override fun onCleared() {
        discoverJob?.cancel()
        super.onCleared()
    }

    private fun shouldUsePendingDiscovered(
        snapshot: StudyCourseSnapshotEntity?,
        pending: PendingDiscoveredSnapshot?,
    ): Boolean {
        if (pending == null) return false
        if (snapshot == null) return !pending.baselineHadRow
        if (snapshot.syncedAtMs > pending.persistedSyncedAtMs) return false
        val caughtUpExact = snapshot.syncedAtMs == pending.persistedSyncedAtMs &&
            snapshot.chaptersJson == pending.persistedChaptersJson &&
            snapshot.title == pending.persistedTitle &&
            snapshot.teacher == pending.persistedTeacher
        return !caughtUpExact
    }

    private sealed interface ObservedSnapshot {
        data object Unset : ObservedSnapshot
        data class Value(val entity: StudyCourseSnapshotEntity?) : ObservedSnapshot
    }

    private data class CourseDetailSyncState(
        val isInitializing: Boolean = true,
        val isDiscovering: Boolean = false,
        val isCreatingPlan: Boolean = false,
        val hasSyncedChapters: Boolean = false,
        val discoverError: String? = null,
        val statusMessage: String? = null,
        val lastObserved: ObservedSnapshot = ObservedSnapshot.Unset,
        val pendingDiscovered: PendingDiscoveredSnapshot? = null,
    )

    private data class PendingDiscoveredSnapshot(
        val snapshot: CxCourseSnapshot,
        val baselineHadRow: Boolean,
        val persistedSyncedAtMs: Long,
        val persistedChaptersJson: String,
        val persistedTitle: String,
        val persistedTeacher: String,
    )

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
