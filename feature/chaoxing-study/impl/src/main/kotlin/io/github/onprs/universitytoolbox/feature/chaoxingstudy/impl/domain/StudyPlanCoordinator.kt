package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.dispatcher.ApplicationScope
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.security.Redactor
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxAttachment
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxChapter
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourse
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseSnapshot
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseStructureHint
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxPacingConfig
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * 供前台服务消费的实时运行概要。
 */
data class StudyServiceStatus(
    val activePlanCount: Int = 0,
    val activeCourseTitle: String = "",
    val activeTaskTitle: String = "",
    val completedTasks: Int = 0,
    val totalTasks: Int = 0,
    val pausedBySystemTimeout: Boolean = false,
)

/**
 * 前台服务启动/停止控制抽象，隔离 Android Service 以利 JVM 单元测试。
 */
interface StudyForegroundServiceController {
    fun ensureRunning()

    fun stopIfIdle()
}

/**
 * 前台服务与调度器之间的最小协作契约，便于服务生命周期隔离测试。
 */
interface StudyForegroundCoordinator {
    val serviceStatus: StateFlow<StudyServiceStatus>

    suspend fun pauseAllPlans(reason: String = "已暂停全部学习计划", isSystemTimeout: Boolean = false)
}

/**
 * 学习通刷课核心调度器：负责课程同步、章节增量发现、计划生命周期与多层热更新并发调度。
 */
@Singleton
class StudyPlanCoordinator @Inject constructor(
    private val mediaRunner: StudyMediaTaskRunner,
    private val workCoordinator: StudyWorkCoordinator,
    private val storage: StudyPlanStorage,
    private val accessGuard: StudyAccessGuard,
    private val serviceController: StudyForegroundServiceController,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : StudyForegroundCoordinator {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val planGenerations = ConcurrentHashMap<String, AtomicLong>()
    private val accountGates = ConcurrentHashMap<String, DynamicConcurrencyGate>()
    private val discoverFlights = DiscoverFlightCoordinator(appScope)
    private val globalGate = DynamicConcurrencyGate(StudyRuntimeSettings.DEFAULT_GLOBAL_CONCURRENCY)
    private val tikuGate = DynamicConcurrencyGate(StudyRuntimeSettings.DEFAULT_TIKU_CONCURRENCY)
    private val pacingMutex = Mutex()
    private val planProgressMutex = Mutex()
    private val snapshotWriteMutex = Mutex()
    private val statusMutex = Mutex()
    private val statusEpoch = AtomicLong(0L)

    @Volatile
    private var pacingInitialized: Boolean = false

    @Volatile
    private var currentPerAccountConcurrency: Int = StudyRuntimeSettings.DEFAULT_PER_ACCOUNT_CONCURRENCY

    private val mutableServiceStatus = MutableStateFlow(StudyServiceStatus())
    override val serviceStatus: StateFlow<StudyServiceStatus> = mutableServiceStatus.asStateFlow()

    init {
        appScope.launch {
            accessGuard.observeAllowed().collect { allowed ->
                if (!allowed && activeJobs.isNotEmpty()) {
                    pauseAllPlans(reason = "当前授权或服务状态已变更，已暂停运行")
                }
            }
        }
    }

    fun observePlans(accountId: String? = null): Flow<List<StudyPlanEntity>> =
        if (accountId == null) storage.planDao.observeAll() else storage.planDao.observeByAccount(accountId)

    fun observePlan(planId: String): Flow<StudyPlanEntity?> = storage.planDao.observeById(planId)

    fun observeTasks(planId: String): Flow<List<StudyTaskEntity>> = storage.taskDao.observeByPlan(planId)

    fun observeLogs(planId: String): Flow<List<StudyRunLogEntity>> = storage.runLogDao.observeRecentByPlan(planId)

    fun observeCourseSnapshots(accountId: String): Flow<List<StudyCourseSnapshotEntity>> =
        storage.snapshotDao.observeByAccount(accountId)

    fun observeCourseSnapshot(accountId: String, courseId: String, clazzId: String): Flow<StudyCourseSnapshotEntity?> =
        storage.snapshotDao.observeCourse(accountId, courseId, clazzId)

    suspend fun getCourseSnapshot(accountId: String, courseId: String, clazzId: String): StudyCourseSnapshotEntity? =
        storage.snapshotDao.getCourse(accountId, courseId, clazzId)

    suspend fun getCourseSnapshots(accountId: String): List<StudyCourseSnapshotEntity> =
        storage.snapshotDao.getByAccount(accountId)

    /** 进程启动或进入工作台时，将异常中断残留的 RUNNING/VERIFYING 任务归位为 PAUSED（严禁触碰 SUBMISSION_UNKNOWN）。 */
    suspend fun recoverInterruptedTasks() {
        if (activeJobs.isNotEmpty()) return
        val nowMs = storage.timeProvider.currentTimeMillis()
        storage.taskDao.transitionStatuses(
            sourceStatuses = listOf(StudyTaskStatus.RUNNING, StudyTaskStatus.VERIFYING),
            targetStatus = StudyTaskStatus.PAUSED,
            nowMs = nowMs,
        )
        for (plan in storage.planDao.getByStatus(StudyPlanStatus.RUNNING)) {
            val done = storage.taskDao.getByPlan(plan.planId).count { it.status == StudyTaskStatus.COMPLETED }
            storage.planDao.updateProgress(
                planId = plan.planId,
                status = StudyPlanStatus.PAUSED,
                completedTasks = done,
                lastMessage = "上次运行已中断，可点击继续从断点恢复",
                updatedAtMs = nowMs,
            )
        }
    }

    /** 同步指定账号的学习通课程列表，事务性替换该账号快照并保留各门课已发现的章节进度与平台原始排序。 */
    suspend fun syncCourses(accountId: String): AppResult<List<CxCourse>> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val res = mediaRunner.listCourses(accountId)
        if (res is AppResult.Failure) {
            storage.recordDiagnosticEvent(
                action = "study_sync_courses",
                status = "FAILURE",
                summary = StudyNativeErrorCodec.decode(res.error.message).detail,
            )
            return res
        }
        val data = (res as AppResult.Success).data
        val dedupedCourses = data.courses.distinctBy { "${it.courseId}_${it.classId}" }
        val nowMs = storage.timeProvider.currentTimeMillis()
        snapshotWriteMutex.withLock {
            val existingByKey = storage.snapshotDao.getByAccount(accountId)
                .associateBy { "${it.courseId}_${it.clazzId}" }
            val merged = mergeSyncedCourseSnapshots(accountId, dedupedCourses, existingByKey, nowMs)
            storage.snapshotDao.replaceForAccount(accountId, merged)
        }
        val closedCount = dedupedCourses.count { it.platformState == StudyCourseOrdering.STATE_CLOSED }
        storage.recordDiagnosticEvent(
            action = "study_sync_courses",
            status = "SUCCESS",
            summary = "已同步 ${dedupedCourses.size} 门课程（进行中 ${dedupedCourses.size - closedCount}，已结课 $closedCount）",
        )
        return AppResult.Success(dedupedCourses)
    }

    /** 发现课程多级章节树与任务点进度（按课程单飞去重，自动利用本地已有结构指纹跳过重复页码枚举）。 */
    suspend fun discoverCourse(
        accountId: String,
        courseRef: CxCourseRef,
        allowCreateIfMissing: Boolean = true,
    ): AppResult<CxCourseSnapshot> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val key = DiscoverFlightKey(accountId, courseRef.courseId, courseRef.classId)
        return when (
            val outcome = discoverFlights.execute(key, allowCreateIfMissing) { allowCreateFlag ->
                executeDiscoverCourse(accountId, courseRef, allowCreateFlag)
            }
        ) {
            is AppResult.Failure -> outcome
            is AppResult.Success -> {
                val result = outcome.data
                val snapshot = if (allowCreateIfMissing && !result.persisted) {
                    persistCourseSnapshot(
                        accountId = accountId,
                        courseRef = courseRef,
                        snap = result.snapshot,
                        baselineSyncedAtMs = result.baselineSyncedAtMs,
                        allowCreateIfMissing = true,
                    ).first
                } else {
                    result.snapshot
                }
                AppResult.Success(snapshot)
            }
        }
    }

    /** 根据选中章节与任务类型创建并启动学习计划。 */
    suspend fun createAndStartPlan(
        accountId: String,
        courseRef: CxCourseRef,
        courseName: String,
        selectedChapterIds: Set<String>,
        enabledKinds: Set<String>,
        workSubmitMode: String,
    ): AppResult<StudyPlanEntity> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val snapshot = storage.snapshotDao.getCourse(accountId, courseRef.courseId, courseRef.classId)
            ?: return AppResult.Failure(DomainError.NotFound("请先同步课程章节目录"))
        val planId = "plan_${UUID.randomUUID()}"
        val nowMs = storage.timeProvider.currentTimeMillis()
        val tasks = buildStudyTasksFromChapters(
            planId = planId,
            accountId = accountId,
            courseRef = courseRef,
            chapters = mediaRunner.decodeChapters(snapshot.chaptersJson),
            selectedChapterIds = selectedChapterIds,
            enabledKinds = enabledKinds,
            nowMs = nowMs,
        )
        if (tasks.isEmpty()) {
            return AppResult.Failure(DomainError.Validation("所选范围内没有待完成的受支持任务点"))
        }
        val plan = StudyPlanEntity(
            planId = planId,
            accountId = accountId,
            courseId = courseRef.courseId,
            clazzId = courseRef.classId,
            cpi = courseRef.cpi,
            courseName = courseName.ifBlank { snapshot.title },
            enabledKindsCsv = enabledKinds.sorted().joinToString(","),
            workSubmitMode = workSubmitMode,
            status = StudyPlanStatus.RUNNING,
            totalTasks = tasks.size,
            completedTasks = 0,
            lastMessage = "学习计划已启动（共 ${tasks.size} 个任务点）",
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
        storage.planDao.upsert(plan)
        storage.taskDao.upsertAll(tasks)
        storage.appendLog(planId, "", "INFO", "plan", "已创建并启动计划，包含 ${tasks.size} 个任务点")
        storage.recordDiagnosticEvent(
            action = "study_plan_start",
            status = "STARTED",
            summary = "${plan.courseName}：共 ${tasks.size} 个任务点",
        )
        launchPlanExecution(planId)
        return AppResult.Success(plan)
    }

    /** 恢复暂停或存在失败/待重试任务的计划。 */
    suspend fun resumePlan(planId: String): AppResult<Unit> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        storage.planDao.getById(planId) ?: return AppResult.Failure(DomainError.NotFound("未找到目标学习计划"))
        val nowMs = storage.timeProvider.currentTimeMillis()
        val tasks = storage.taskDao.getByPlan(planId)
        for (task in tasks) {
            if (task.status in RESUMABLE_STATUSES) {
                storage.taskDao.updateExecutionState(
                    taskId = task.taskId,
                    status = StudyTaskStatus.PENDING,
                    playedSec = task.playedSec,
                    mediaPlanJson = null,
                    failureClass = "",
                    failureDetail = "",
                    updatedAtMs = nowMs,
                )
            }
        }
        val doneCount = tasks.count { it.status == StudyTaskStatus.COMPLETED }
        storage.planDao.updateProgress(planId, StudyPlanStatus.RUNNING, doneCount, "正在恢复执行", nowMs)
        launchPlanExecution(planId)
        return AppResult.Success(Unit)
    }

    /** 暂停指定计划，等待旧执行协程退出并保留播放秒数断点。 */
    suspend fun pausePlan(planId: String, reason: String = "已暂停，可随时恢复") {
        cancelAndAwaitPlanJob(planId)
        val nowMs = storage.timeProvider.currentTimeMillis()
        val tasks = storage.taskDao.getByPlan(planId)
        for (task in tasks) {
            if (task.status == StudyTaskStatus.RUNNING || task.status == StudyTaskStatus.VERIFYING) {
                storage.taskDao.updateExecutionState(
                    taskId = task.taskId,
                    status = StudyTaskStatus.PAUSED,
                    playedSec = task.playedSec,
                    mediaPlanJson = null,
                    failureClass = "",
                    failureDetail = reason,
                    updatedAtMs = nowMs,
                )
            }
        }
        val done = tasks.count { it.status == StudyTaskStatus.COMPLETED }
        storage.planDao.updateProgress(planId, StudyPlanStatus.PAUSED, done, reason, nowMs)
        storage.appendLog(planId, "", "INFO", "plan", reason)
        refreshServiceStatus()
        if (activeJobs.isEmpty()) serviceController.stopIfIdle()
    }

    /** 停止并终止指定计划。 */
    suspend fun stopPlan(planId: String) {
        cancelAndAwaitPlanJob(planId)
        val nowMs = storage.timeProvider.currentTimeMillis()
        val tasks = storage.taskDao.getByPlan(planId)
        for (task in tasks) {
            if (task.status in STOPPABLE_TASK_STATUSES) {
                storage.taskDao.updateExecutionState(
                    taskId = task.taskId,
                    status = StudyTaskStatus.PAUSED,
                    playedSec = task.playedSec,
                    mediaPlanJson = null,
                    failureClass = "",
                    failureDetail = "计划已手动停止",
                    updatedAtMs = nowMs,
                )
            }
        }
        val done = tasks.count { it.status == StudyTaskStatus.COMPLETED }
        storage.planDao.updateProgress(planId, StudyPlanStatus.STOPPED, done, "计划已停止", nowMs)
        refreshServiceStatus()
        if (activeJobs.isEmpty()) serviceController.stopIfIdle()
    }

    override suspend fun pauseAllPlans(reason: String, isSystemTimeout: Boolean) {
        for (planId in activeJobs.keys.toList()) {
            pausePlan(planId, reason = reason)
        }
        if (isSystemTimeout) {
            mutableServiceStatus.update { current ->
                current.copy(
                    activePlanCount = activeJobs.size,
                    pausedBySystemTimeout = true,
                )
            }
        }
    }

    suspend fun deletePlan(planId: String) {
        cancelAndAwaitPlanJob(planId)
        for (task in storage.taskDao.getByPlan(planId)) {
            workCoordinator.clearDraftsForTask(task.taskId)
        }
        storage.taskDao.deleteByPlan(planId)
        storage.planDao.deleteById(planId)
        planGenerations.remove(planId)
        refreshServiceStatus()
        if (activeJobs.isEmpty()) serviceController.stopIfIdle()
    }

    suspend fun verifyTaskStatus(taskId: String): AppResult<Boolean> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val task = storage.taskDao.getById(taskId)
            ?: return AppResult.Failure(DomainError.NotFound("未找到目标任务"))
        val res = mediaRunner.verifyTaskStatus(taskId)
        if (res is AppResult.Success) {
            recomputePlanProgress(task.planId, finalize = true)
        }
        return res
    }

    suspend fun submitReviewedWork(taskId: String): AppResult<String> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val task = storage.taskDao.getById(taskId)
            ?: return AppResult.Failure(DomainError.NotFound("未找到测验任务"))
        val res = workCoordinator.submitReviewedWork(taskId) { submitted ->
            mediaRunner.verifyAfterExecution(submitted)
        }
        recomputePlanProgress(task.planId, finalize = true)
        return res
    }

    suspend fun updateRuntimeSettings(settings: StudyRuntimeSettings): AppResult<Unit> = pacingMutex.withLock {
        storage.preferencesRepository.updateSettings(settings)
        syncGateLimits(settings)
        val res = mediaRunner.updatePacing(buildChaoxingPacingConfig(settings))
        if (res is AppResult.Success) {
            pacingInitialized = true
        }
        res
    }

    private suspend fun executeDiscoverCourse(
        accountId: String,
        courseRef: CxCourseRef,
        allowCreateIfMissing: AtomicBoolean,
    ): AppResult<DiscoverFlightOutcome> {
        ensureInitialPacingSynced()
        val existing = storage.snapshotDao.getCourse(accountId, courseRef.courseId, courseRef.classId)
        val baselineSyncedAtMs = existing?.syncedAtMs ?: Long.MIN_VALUE
        val hint = existing?.let { buildCourseStructureHint(it, mediaRunner::decodeChapters) }
        val res = mediaRunner.discoverCourseSnapshot(accountId, courseRef, hint)
        if (res is AppResult.Failure) return res
        val snap = (res as AppResult.Success).data
        val (persistedSnap, persisted) = persistCourseSnapshot(
            accountId = accountId,
            courseRef = courseRef,
            snap = snap,
            baselineSyncedAtMs = baselineSyncedAtMs,
            allowCreateIfMissing = allowCreateIfMissing.get(),
        )
        return AppResult.Success(DiscoverFlightOutcome(persistedSnap, persisted, baselineSyncedAtMs))
    }

    private fun launchPlanExecution(planId: String) {
        val generation = nextPlanGeneration(planId)
        activeJobs.remove(planId)?.cancel()
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            try {
                ensureInitialPacingSynced()
                executePlanLoop(planId, generation)
            } catch (_: CancellationException) {
                // 取消由 pausePlan / stopPlan / 授权变更落盘
            } finally {
                activeJobs.remove(planId, coroutineContext[Job])
                refreshServiceStatus()
                if (activeJobs.isEmpty()) serviceController.stopIfIdle()
            }
        }
        activeJobs[planId] = job
        mutableServiceStatus.update { current ->
            current.copy(
                activePlanCount = activeJobs.size,
                pausedBySystemTimeout = false,
            )
        }
        serviceController.ensureRunning()
        refreshServiceStatus()
        job.start()
    }

    private suspend fun executePlanLoop(planId: String, generation: Long) {
        val plan = storage.planDao.getById(planId) ?: return
        val pendingTasks = storage.taskDao.getByPlan(planId).filter {
            it.status == StudyTaskStatus.PENDING || it.status == StudyTaskStatus.PAUSED
        }
        val accountGate = gateForAccount(plan.accountId)
        coroutineScope {
            pendingTasks.map { task ->
                async {
                    globalGate.withPermit {
                        accountGate.withPermit { runSingleTask(plan, task, generation) }
                    }
                }
            }.awaitAll()
        }
        if (isPlanGenerationActive(planId, generation)) {
            recomputePlanProgress(planId, finalize = true, expectedGeneration = generation)
        }
    }

    private suspend fun runSingleTask(plan: StudyPlanEntity, initialTask: StudyTaskEntity, generation: Long) {
        if (!isPlanGenerationActive(plan.planId, generation)) return
        val task = storage.taskDao.getById(initialTask.taskId) ?: return
        if (task.status == StudyTaskStatus.COMPLETED || task.status == StudyTaskStatus.WAITING_REVIEW) return
        updateServiceActiveTask(plan.courseName, task.title)
        storage.taskDao.updateExecutionState(
            taskId = task.taskId,
            status = StudyTaskStatus.RUNNING,
            playedSec = task.playedSec,
            mediaPlanJson = null,
            failureClass = "",
            failureDetail = "",
            updatedAtMs = storage.timeProvider.currentTimeMillis(),
        )
        val result: AppResult<Unit> = when (task.kind) {
            KIND_VIDEO, KIND_AUDIO -> mediaRunner.executeMediaTask(task) {
                isPlanGenerationActive(plan.planId, generation)
            }

            KIND_DOCUMENT -> mediaRunner.executeDocumentTask(task)
            KIND_QUIZ -> executeQuizTask(plan, task)
            else -> markSkippedTask(task)
        }
        if (!isPlanGenerationActive(plan.planId, generation)) return
        if (result is AppResult.Failure) {
            handleTaskFailure(task, result.error)
        }
        recomputePlanProgress(plan.planId, expectedGeneration = generation)
    }

    private suspend fun executeQuizTask(plan: StudyPlanEntity, task: StudyTaskEntity): AppResult<Unit> {
        val quizRes = workCoordinator.executeQuizTask(
            task = task,
            submitMode = plan.workSubmitMode,
            tikuGate = tikuGate,
            onVerifyAfterSubmit = { mediaRunner.verifyAfterExecution(it) },
        )
        return when (quizRes) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> quizRes
        }
    }

    private suspend fun markSkippedTask(task: StudyTaskEntity): AppResult<Unit> {
        storage.taskDao.updateExecutionState(
            taskId = task.taskId,
            status = StudyTaskStatus.SKIPPED,
            playedSec = 0,
            mediaPlanJson = null,
            failureClass = "",
            failureDetail = "当前任务类型暂不支持自动执行",
            updatedAtMs = storage.timeProvider.currentTimeMillis(),
        )
        return AppResult.Success(Unit)
    }

    private suspend fun handleTaskFailure(task: StudyTaskEntity, error: DomainError) {
        val latest = storage.taskDao.getById(task.taskId) ?: task
        val parsed = StudyNativeErrorCodec.decode(error.message)
        val nextStatus = when (parsed.failureClass) {
            "verification_required" -> StudyTaskStatus.NEEDS_VERIFICATION
            "identity_invalid" -> StudyTaskStatus.AUTH_EXPIRED
            "submission_unknown" -> StudyTaskStatus.SUBMISSION_UNKNOWN
            "stopped", "cancelled" -> StudyTaskStatus.PAUSED
            else -> StudyTaskStatus.FAILED
        }
        val cleanDetail = Redactor.redactText(parsed.detail)
        storage.taskDao.updateExecutionState(
            taskId = latest.taskId,
            status = nextStatus,
            playedSec = latest.playedSec,
            mediaPlanJson = null,
            failureClass = parsed.failureClass,
            failureDetail = cleanDetail,
            updatedAtMs = storage.timeProvider.currentTimeMillis(),
        )
        storage.appendLog(latest.planId, latest.taskId, "WARN", parsed.failureClass, "${latest.title}: $cleanDetail")
    }

    private suspend fun recomputePlanProgress(
        planId: String,
        finalize: Boolean = false,
        expectedGeneration: Long? = null,
    ) {
        var updated = false
        var finishEvent: Pair<String, String>? = null
        planProgressMutex.withLock {
            if (expectedGeneration != null && !isPlanGenerationActive(planId, expectedGeneration)) return@withLock
            val plan = storage.planDao.getById(planId) ?: return@withLock
            val isStopped = plan.status == StudyPlanStatus.PAUSED || plan.status == StudyPlanStatus.STOPPED
            if (expectedGeneration != null && isStopped) return@withLock
            val tasks = storage.taskDao.getByPlan(planId)
            val progress = evaluatePlanProgress(plan, tasks, finalize)
            syncCompletedTasksIntoCourseSnapshot(plan, tasks)
            storage.planDao.updateProgress(
                planId,
                progress.nextStatus,
                progress.completed,
                progress.message,
                storage.timeProvider.currentTimeMillis(),
            )
            updated = true
            finishEvent = progress.finishEvent
        }
        if (!updated) return
        finishEvent?.let { (status, summary) ->
            storage.recordDiagnosticEvent("study_plan_finish", status, summary)
        }
        refreshServiceStatus()
    }

    private suspend fun syncCompletedTasksIntoCourseSnapshot(plan: StudyPlanEntity, tasks: List<StudyTaskEntity>) {
        val matcher = buildCompletedTaskMatcher(tasks) ?: return
        snapshotWriteMutex.withLock {
            val snapshot = storage.snapshotDao.getCourse(plan.accountId, plan.courseId, plan.clazzId)
                ?: return@withLock
            val chapters = mediaRunner.decodeChapters(snapshot.chaptersJson)
            if (chapters.isEmpty()) return@withLock
            val updatedChapters = applyCompletedMatcherToChapters(chapters, matcher) ?: return@withLock
            val allPoints = collectActiveTaskPoints(updatedChapters)
            val nextSyncedAtMs = maxOf(snapshot.syncedAtMs + 1L, storage.timeProvider.currentTimeMillis())
            storage.snapshotDao.upsert(
                snapshot.copy(
                    chaptersJson = mediaRunner.encodeChapters(updatedChapters),
                    totalTaskPoints = allPoints.size,
                    passedTaskPoints = allPoints.count { it.passed },
                    syncedAtMs = nextSyncedAtMs,
                    progressSyncedAtMs = nextSyncedAtMs,
                ),
            )
        }
    }

    private suspend fun persistCourseSnapshot(
        accountId: String,
        courseRef: CxCourseRef,
        snap: CxCourseSnapshot,
        baselineSyncedAtMs: Long,
        allowCreateIfMissing: Boolean,
    ): Pair<CxCourseSnapshot, Boolean> {
        val nowMs = storage.timeProvider.currentTimeMillis()
        return snapshotWriteMutex.withLock {
            val latest = storage.snapshotDao.getCourse(accountId, courseRef.courseId, courseRef.classId)
            if (latest == null && !allowCreateIfMissing) return@withLock snap to false
            val effectiveChapters = if (latest != null && latest.syncedAtMs > baselineSyncedAtMs) {
                preserveConcurrentPassedPoints(snap.chapters, mediaRunner.decodeChapters(latest.chaptersJson))
            } else {
                snap.chapters
            }
            storage.snapshotDao.upsert(
                buildPersistedCourseSnapshot(
                    accountId = accountId,
                    courseRef = courseRef,
                    snap = snap,
                    effectiveChapters = effectiveChapters,
                    encodedChapters = mediaRunner.encodeChapters(effectiveChapters),
                    latest = latest,
                    nowMs = nowMs,
                ),
            )
            val resolved = if (effectiveChapters === snap.chapters) snap else snap.copy(chapters = effectiveChapters)
            resolved to true
        }
    }

    private suspend fun ensureInitialPacingSynced() {
        if (pacingInitialized) return
        pacingMutex.withLock {
            if (pacingInitialized) return
            val settings = storage.preferencesRepository.getCurrentSettings()
            syncGateLimits(settings)
            val res = mediaRunner.updatePacing(buildChaoxingPacingConfig(settings))
            if (res is AppResult.Success) {
                pacingInitialized = true
            }
        }
    }

    private fun syncGateLimits(settings: StudyRuntimeSettings) {
        currentPerAccountConcurrency = settings.perAccountConcurrency
        globalGate.updateLimit(settings.globalConcurrency)
        tikuGate.updateLimit(settings.tikuConcurrency)
        for (gate in accountGates.values) {
            gate.updateLimit(settings.perAccountConcurrency)
        }
    }

    private fun gateForAccount(accountId: String): DynamicConcurrencyGate = accountGates.computeIfAbsent(accountId) {
        DynamicConcurrencyGate(currentPerAccountConcurrency)
    }

    private suspend fun cancelAndAwaitPlanJob(planId: String) {
        nextPlanGeneration(planId)
        val oldJob = activeJobs.remove(planId)
        if (oldJob != null) {
            oldJob.cancel()
            withTimeoutOrNull(STOP_JOIN_TIMEOUT_MS) { oldJob.join() }
        }
    }

    private fun nextPlanGeneration(planId: String): Long =
        planGenerations.computeIfAbsent(planId) { AtomicLong(0L) }.incrementAndGet()

    private fun isPlanGenerationActive(planId: String, generation: Long): Boolean =
        planGenerations[planId]?.get() == generation

    private fun updateServiceActiveTask(courseTitle: String, taskTitle: String) {
        mutableServiceStatus.update { current ->
            current.copy(
                activePlanCount = activeJobs.size,
                activeCourseTitle = courseTitle,
                activeTaskTitle = taskTitle,
            )
        }
    }

    private fun refreshServiceStatus() {
        val ticket = statusEpoch.incrementAndGet()
        appScope.launch {
            statusMutex.withLock {
                if (ticket < statusEpoch.get()) return@withLock
                val activeIds = activeJobs.keys.toList()
                var completed = 0
                var total = 0
                var courseTitle = mutableServiceStatus.value.activeCourseTitle
                for (id in activeIds) {
                    val p = storage.planDao.getById(id) ?: continue
                    completed += p.completedTasks
                    total += p.totalTasks
                    if (courseTitle.isBlank()) courseTitle = p.courseName
                }
                if (ticket < statusEpoch.get()) return@withLock
                val currentCount = activeJobs.size
                mutableServiceStatus.update { current ->
                    current.copy(
                        activePlanCount = currentCount,
                        activeCourseTitle = if (currentCount == 0) "" else courseTitle,
                        activeTaskTitle = if (currentCount == 0) "" else current.activeTaskTitle,
                        completedTasks = if (currentCount == 0) 0 else completed,
                        totalTasks = if (currentCount == 0) 0 else total,
                    )
                }
            }
        }
    }

    companion object {
        const val KIND_VIDEO = "video"
        const val KIND_AUDIO = "audio"
        const val KIND_DOCUMENT = "document"
        const val KIND_QUIZ = "quiz"
        val SUPPORTED_KINDS = setOf(KIND_VIDEO, KIND_AUDIO, KIND_DOCUMENT, KIND_QUIZ)

        private val CHAPTER_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }

        fun decodeChapters(chaptersJson: String): List<CxChapter> =
            runCatching { CHAPTER_JSON.decodeFromString<List<CxChapter>>(chaptersJson) }.getOrDefault(emptyList())
    }
}

private val RESUMABLE_STATUSES = setOf(
    StudyTaskStatus.PAUSED,
    StudyTaskStatus.FAILED,
    StudyTaskStatus.AUTH_EXPIRED,
    StudyTaskStatus.NEEDS_VERIFICATION,
)
private val STOPPABLE_TASK_STATUSES = setOf(
    StudyTaskStatus.RUNNING,
    StudyTaskStatus.PENDING,
    StudyTaskStatus.VERIFYING,
)
private val FINISHED_STATUSES = setOf(StudyTaskStatus.COMPLETED, StudyTaskStatus.SKIPPED)
private val ATTENTION_STATUSES = setOf(
    StudyTaskStatus.NEEDS_VERIFICATION,
    StudyTaskStatus.AUTH_EXPIRED,
    StudyTaskStatus.SUBMISSION_UNKNOWN,
    StudyTaskStatus.FAILED,
)
private const val STOP_JOIN_TIMEOUT_MS = 2_000L

private data class DiscoverFlightKey(val accountId: String, val courseId: String, val clazzId: String)

private data class DiscoverFlightOutcome(
    val snapshot: CxCourseSnapshot,
    val persisted: Boolean,
    val baselineSyncedAtMs: Long,
)

private class DiscoverFlight(
    val deferred: Deferred<AppResult<DiscoverFlightOutcome>>,
    val allowCreateIfMissing: AtomicBoolean,
    var waiters: Int = 1,
    var finished: Boolean = false,
) {
    val isJoinable: Boolean get() = !finished && waiters > 0 && !deferred.isCompleted
}

private class DiscoverFlightCoordinator(private val appScope: CoroutineScope) {
    private val lock = Any()
    private val inFlight = HashMap<DiscoverFlightKey, DiscoverFlight>()

    suspend fun execute(
        key: DiscoverFlightKey,
        allowCreateIfMissing: Boolean,
        block: suspend (AtomicBoolean) -> AppResult<DiscoverFlightOutcome>,
    ): AppResult<DiscoverFlightOutcome> {
        val (flight, created) = acquire(key, allowCreateIfMissing, block)
        if (created) {
            flight.deferred.start()
        }
        return try {
            flight.deferred.await()
        } finally {
            release(key, flight)
        }
    }

    private fun acquire(
        key: DiscoverFlightKey,
        allowCreateIfMissing: Boolean,
        block: suspend (AtomicBoolean) -> AppResult<DiscoverFlightOutcome>,
    ): Pair<DiscoverFlight, Boolean> = synchronized(lock) {
        val existing = inFlight[key]
        if (existing != null && existing.isJoinable) {
            existing.waiters++
            if (allowCreateIfMissing) existing.allowCreateIfMissing.set(true)
            return@synchronized existing to false
        }
        val created = create(key, allowCreateIfMissing, block)
        inFlight[key] = created
        created to true
    }

    private fun release(key: DiscoverFlightKey, flight: DiscoverFlight) {
        val toCancel = synchronized(lock) {
            flight.waiters--
            if (flight.waiters <= 0 && !flight.finished) {
                flight.finished = true
                if (inFlight[key] === flight) inFlight.remove(key)
                flight.deferred
            } else {
                null
            }
        }
        toCancel?.cancel()
    }

    private fun create(
        key: DiscoverFlightKey,
        allowCreateIfMissing: Boolean,
        block: suspend (AtomicBoolean) -> AppResult<DiscoverFlightOutcome>,
    ): DiscoverFlight {
        val allowCreateFlag = AtomicBoolean(allowCreateIfMissing)
        lateinit var flight: DiscoverFlight
        val deferred = appScope.async(start = CoroutineStart.LAZY) {
            try {
                block(allowCreateFlag)
            } finally {
                synchronized(lock) {
                    flight.finished = true
                    if (inFlight[key] === flight) inFlight.remove(key)
                }
            }
        }
        flight = DiscoverFlight(deferred = deferred, allowCreateIfMissing = allowCreateFlag)
        return flight
    }
}

private data class PlanProgressEvaluation(
    val nextStatus: String,
    val completed: Int,
    val message: String,
    val finishEvent: Pair<String, String>?,
)

private fun evaluatePlanProgress(
    plan: StudyPlanEntity,
    tasks: List<StudyTaskEntity>,
    finalize: Boolean,
): PlanProgressEvaluation {
    val completed = tasks.count { it.status in FINISHED_STATUSES }
    val hasReview = tasks.any { it.status == StudyTaskStatus.WAITING_REVIEW }
    val hasAttention = tasks.any { it.status in ATTENTION_STATUSES }
    val nextStatus = resolveNextPlanStatus(
        current = plan.status,
        allFinished = completed == tasks.size,
        finalize = finalize,
        needsAttention = hasReview || hasAttention,
    )
    val message = resolvePlanStatusMessage(nextStatus, completed, tasks.size, hasReview, plan.lastMessage)
    val isTerminalTransition = nextStatus != plan.status &&
        (nextStatus == StudyPlanStatus.COMPLETED || nextStatus == StudyPlanStatus.ATTENTION_REQUIRED)
    val finishEvent = if (isTerminalTransition) {
        nextStatus to "${plan.courseName}：$completed/${tasks.size}（$message）"
    } else {
        null
    }
    return PlanProgressEvaluation(nextStatus, completed, message, finishEvent)
}

private fun resolveNextPlanStatus(
    current: String,
    allFinished: Boolean,
    finalize: Boolean,
    needsAttention: Boolean,
): String = when {
    allFinished -> StudyPlanStatus.COMPLETED
    !finalize -> current
    needsAttention -> StudyPlanStatus.ATTENTION_REQUIRED
    else -> StudyPlanStatus.PAUSED
}

private fun resolvePlanStatusMessage(
    status: String,
    completed: Int,
    total: Int,
    hasReview: Boolean,
    fallback: String,
): String = when (status) {
    StudyPlanStatus.COMPLETED -> "全部任务点已完成并通过平台核验"
    StudyPlanStatus.ATTENTION_REQUIRED -> if (hasReview) "有章节测验等待审阅确认" else "部分任务存在异常需处理"
    StudyPlanStatus.RUNNING -> "已完成 $completed / $total"
    else -> fallback
}

private fun buildPersistedCourseSnapshot(
    accountId: String,
    courseRef: CxCourseRef,
    snap: CxCourseSnapshot,
    effectiveChapters: List<CxChapter>,
    encodedChapters: String,
    latest: StudyCourseSnapshotEntity?,
    nowMs: Long,
): StudyCourseSnapshotEntity {
    val allPoints = collectActiveTaskPoints(effectiveChapters)
    val resolvedTitle = snap.title.ifBlank { latest?.title.orEmpty() }
    val resolvedTeacher = StudyCourseOrdering.sanitizeTeacher(
        StudyCourseOrdering.sanitizeTeacher(snap.teacher).ifBlank { latest?.teacher.orEmpty() },
    )
    val nextSyncedAtMs = computeMonotonicSyncedAt(latest, encodedChapters, resolvedTitle, resolvedTeacher, nowMs)
    return StudyCourseSnapshotEntity(
        accountId = accountId,
        courseId = courseRef.courseId,
        clazzId = courseRef.classId,
        cpi = courseRef.cpi.ifBlank { latest?.cpi.orEmpty() },
        title = resolvedTitle,
        teacher = resolvedTeacher,
        coverUrl = latest?.coverUrl.orEmpty(),
        platformState = latest?.platformState ?: "active",
        platformModifiedAt = snap.platformModifiedAt,
        chaptersJson = encodedChapters,
        totalTaskPoints = allPoints.size,
        passedTaskPoints = allPoints.count { it.passed },
        syncedAtMs = nextSyncedAtMs,
        sortOrder = latest?.sortOrder ?: 0,
        progressSyncedAtMs = nextSyncedAtMs,
    )
}

private const val MIN_FLOOR_INTERVAL_MS = 10L
private const val FLOOR_INTERVAL_DIVISOR = 3L
private const val MAX_CHAPTER_CARDS = 32

private data class CompletedTaskKey(val chapterId: String, val jobId: String, val objectId: String)

private data class CompletedTaskMatcher(
    val exactKeys: Set<CompletedTaskKey>,
    val chapterJobKeys: Set<Pair<String, String>>,
) {
    fun matches(chapterId: String, att: CxAttachment): Boolean {
        if (att.passed || att.taskPointId.isBlank()) return false
        return CompletedTaskKey(chapterId, att.taskPointId, att.objectId) in exactKeys ||
            (chapterId to att.taskPointId) in chapterJobKeys
    }
}

private fun buildCompletedTaskMatcher(tasks: List<StudyTaskEntity>): CompletedTaskMatcher? {
    val exactKeys = HashSet<CompletedTaskKey>()
    val chapterJobKeys = HashSet<Pair<String, String>>()
    for (task in tasks) {
        if (task.status != StudyTaskStatus.COMPLETED || task.jobId.isBlank()) continue
        if (task.objectId.isNotBlank()) {
            exactKeys += CompletedTaskKey(task.chapterId, task.jobId, task.objectId)
        } else {
            chapterJobKeys += task.chapterId to task.jobId
        }
    }
    if (exactKeys.isEmpty() && chapterJobKeys.isEmpty()) return null
    return CompletedTaskMatcher(exactKeys, chapterJobKeys)
}

private fun buildPassedPointMatcher(chapters: List<CxChapter>): CompletedTaskMatcher? {
    val exactKeys = HashSet<CompletedTaskKey>()
    val chapterJobKeys = HashSet<Pair<String, String>>()
    chapters.asSequence()
        .filterNot { it.isGroup || it.closed }
        .forEach { chapter ->
            chapter.attachments.asSequence()
                .filter { it.passed && it.taskPointId.isNotBlank() }
                .forEach { att ->
                    if (att.objectId.isNotBlank()) {
                        exactKeys += CompletedTaskKey(chapter.chapterId, att.taskPointId, att.objectId)
                    } else {
                        chapterJobKeys += chapter.chapterId to att.taskPointId
                    }
                }
        }
    if (exactKeys.isEmpty() && chapterJobKeys.isEmpty()) return null
    return CompletedTaskMatcher(exactKeys, chapterJobKeys)
}

private fun applyCompletedMatcherToChapters(
    chapters: List<CxChapter>,
    matcher: CompletedTaskMatcher,
): List<CxChapter>? {
    var changed = false
    val updated = chapters.map { chapter ->
        if (chapter.isGroup || chapter.closed) return@map chapter
        val updatedAtts = chapter.attachments.map { att ->
            if (matcher.matches(chapter.chapterId, att)) {
                changed = true
                att.copy(passed = true, passedKnown = true)
            } else {
                att
            }
        }
        if (updatedAtts == chapter.attachments) chapter else chapter.copy(attachments = updatedAtts)
    }
    return if (changed) updated else null
}

private fun preserveConcurrentPassedPoints(
    incomingChapters: List<CxChapter>,
    latestChapters: List<CxChapter>,
): List<CxChapter> {
    val matcher = buildPassedPointMatcher(latestChapters) ?: return incomingChapters
    return applyCompletedMatcherToChapters(incomingChapters, matcher) ?: incomingChapters
}

private fun collectActiveTaskPoints(chapters: List<CxChapter>): List<CxAttachment> = chapters
    .filterNot { it.isGroup || it.closed }
    .flatMap { it.attachments }
    .filter { it.taskPointId.isNotBlank() }

private fun computeMonotonicSyncedAt(
    latest: StudyCourseSnapshotEntity?,
    encodedChapters: String,
    resolvedTitle: String,
    resolvedTeacher: String,
    nowMs: Long,
): Long {
    if (latest == null) return nowMs
    val changed = latest.chaptersJson != encodedChapters ||
        latest.title != resolvedTitle ||
        latest.teacher != resolvedTeacher ||
        latest.progressSyncedAtMs == 0L
    return if (changed) maxOf(latest.syncedAtMs + 1L, nowMs) else maxOf(latest.syncedAtMs, nowMs)
}

private fun mergeSyncedCourseSnapshots(
    accountId: String,
    courses: List<CxCourse>,
    existingByKey: Map<String, StudyCourseSnapshotEntity>,
    nowMs: Long,
): List<StudyCourseSnapshotEntity> = courses.mapIndexed { index, course ->
    val existing = existingByKey["${course.courseId}_${course.classId}"]
    val resolvedTitle = course.title.ifBlank { existing?.title.orEmpty() }
    val resolvedTeacher = StudyCourseOrdering.sanitizeTeacher(
        StudyCourseOrdering.sanitizeTeacher(course.teacher).ifBlank { existing?.teacher.orEmpty() },
    )
    val resolvedCover = course.coverUrl.ifBlank { existing?.coverUrl.orEmpty() }
    val resolvedState = course.platformState.ifBlank { "active" }
    val changed = existing != null &&
        hasCourseMetadataChanged(
            existing,
            course.cpi,
            resolvedTitle,
            resolvedTeacher,
            resolvedCover,
            resolvedState,
            index,
        )
    val syncedAt = when {
        existing == null -> nowMs
        changed -> maxOf(existing.syncedAtMs + 1L, nowMs)
        else -> maxOf(existing.syncedAtMs, nowMs)
    }
    StudyCourseSnapshotEntity(
        accountId = accountId,
        courseId = course.courseId,
        clazzId = course.classId,
        cpi = course.cpi,
        title = resolvedTitle,
        teacher = resolvedTeacher,
        coverUrl = resolvedCover,
        platformState = resolvedState,
        platformModifiedAt = existing?.platformModifiedAt ?: 0L,
        chaptersJson = existing?.chaptersJson ?: "[]",
        totalTaskPoints = existing?.totalTaskPoints ?: 0,
        passedTaskPoints = existing?.passedTaskPoints ?: 0,
        syncedAtMs = syncedAt,
        sortOrder = index,
        progressSyncedAtMs = existing?.progressSyncedAtMs ?: 0L,
    )
}

private fun hasCourseMetadataChanged(
    existing: StudyCourseSnapshotEntity,
    cpi: String,
    title: String,
    teacher: String,
    coverUrl: String,
    platformState: String,
    sortOrder: Int,
): Boolean = existing.cpi != cpi ||
    existing.title != title ||
    existing.teacher != teacher ||
    existing.coverUrl != coverUrl ||
    existing.platformState != platformState ||
    existing.sortOrder != sortOrder

private fun buildChaoxingPacingConfig(settings: StudyRuntimeSettings): CxPacingConfig {
    val intervalMs = settings.requestIntervalMs.coerceAtLeast(1L)
    val floorMs = (intervalMs / FLOOR_INTERVAL_DIVISOR)
        .coerceAtLeast(MIN_FLOOR_INTERVAL_MS)
        .coerceAtMost(intervalMs)
    return CxPacingConfig(
        chapterConcurrency = CxPacingConfig.DEFAULT_CHAPTER_CONCURRENCY,
        requestIntervalMs = intervalMs,
        requestIntervalFloorMs = floorMs,
        requestBurst = CxPacingConfig.DEFAULT_REQUEST_BURST,
    )
}

private fun buildCourseStructureHint(
    snapshot: StudyCourseSnapshotEntity,
    decodeChapters: (String) -> List<CxChapter>,
): CxCourseStructureHint? {
    if (snapshot.platformModifiedAt <= 0L) return null
    val indexes = LinkedHashMap<String, List<Int>>()
    decodeChapters(snapshot.chaptersJson)
        .filterNot { it.isGroup || it.closed || it.chapterId.isBlank() }
        .forEach { chapter ->
            val validCardIndexes = chapter.cardIndexes
                .filter { it in 0 until MAX_CHAPTER_CARDS }
                .distinct()
                .sorted()
            indexes[chapter.chapterId] = when {
                validCardIndexes.isNotEmpty() -> validCardIndexes
                chapter.attachments.isEmpty() -> emptyList()
                else ->
                    chapter.attachments
                        .map { it.cardIndex }
                        .filter { it in 0 until MAX_CHAPTER_CARDS }
                        .distinct()
                        .sorted()
            }
        }
    return if (indexes.isEmpty()) null else CxCourseStructureHint(snapshot.platformModifiedAt, indexes)
}

private fun buildStudyTasksFromChapters(
    planId: String,
    accountId: String,
    courseRef: CxCourseRef,
    chapters: List<CxChapter>,
    selectedChapterIds: Set<String>,
    enabledKinds: Set<String>,
    nowMs: Long,
): List<StudyTaskEntity> {
    val list = ArrayList<StudyTaskEntity>()
    var order = 0
    chapters
        .filterNot { it.isGroup || it.closed }
        .filter { selectedChapterIds.isEmpty() || it.chapterId in selectedChapterIds }
        .forEach { chapter ->
            chapter.attachments
                .filter { isEligibleStudyAttachment(it, enabledKinds) }
                .forEach { att ->
                    list.add(
                        StudyTaskEntity(
                            taskId = "task_${UUID.randomUUID()}",
                            planId = planId,
                            accountId = accountId,
                            courseId = courseRef.courseId,
                            clazzId = courseRef.classId,
                            cpi = courseRef.cpi,
                            chapterId = chapter.chapterId,
                            chapterTitle = chapter.title.ifBlank { chapter.number },
                            cardIndex = att.cardIndex,
                            objectId = att.objectId,
                            jobId = att.taskPointId,
                            kind = att.kind,
                            title = att.title.ifBlank { "${chapter.title} (${att.kind})" },
                            status = StudyTaskStatus.PENDING,
                            durationSec = att.durationSeconds.toInt().coerceAtLeast(0),
                            playedSec = att.playedSeconds.toInt().coerceAtLeast(0),
                            sortOrder = order++,
                            updatedAtMs = nowMs,
                        ),
                    )
                }
        }
    return list
}

private fun isEligibleStudyAttachment(att: CxAttachment, enabledKinds: Set<String>): Boolean =
    att.taskPointId.isNotBlank() &&
        !att.passed &&
        att.kind in enabledKinds &&
        att.kind in StudyPlanCoordinator.SUPPORTED_KINDS
