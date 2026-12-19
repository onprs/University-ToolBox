package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.core.common.dispatcher.ApplicationScope
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuGrabEventPayloadDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuGrabJobParamsDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJobEventDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * 自动抢活动前台服务通知栏状态快照。
 */
data class PocketUniGrabServiceStatus(
    val activeTaskCount: Int = 0,
    val primaryTaskTitle: String = "",
    val joinedCount: Int = 0,
    val attemptsCount: Int = 0,
    val latestSummary: String = "",
)

/**
 * 供前台服务消费的协调器窄接口，便于单测替身隔离。
 */
interface PocketUniGrabForegroundCoordinator {
    val serviceStatus: StateFlow<PocketUniGrabServiceStatus>

    suspend fun stopAllTasks(reason: String, isSystemTimeout: Boolean = false)
}

/**
 * 前台服务按需启停控制器抽象。
 */
interface PocketUniGrabForegroundServiceController {
    fun ensureRunning()

    fun stopIfIdle()
}

private data class ActiveGrabMonitor(val accountId: String, val job: Job)

/**
 * 第二课堂自动抢活动托管引擎协调器：
 * - 负责启动、停止 Go 侧 `grab.run` 托管任务，消费推+拉双模事件流并按 `(taskId, seq)` 幂等落盘至 Room；
 * - 实时订阅授权/远程熔断与账号移除变更，及时停止运行中任务并释放前台保活服务。
 */
@Singleton
class PocketUniGrabCoordinator @Inject constructor(
    private val gateway: PocketUniNativeGateway,
    private val accountRepository: PocketUniAccountRepository,
    private val grabTaskDao: PocketUniGrabTaskDao,
    private val grabEventDao: PocketUniGrabEventDao,
    private val accessGuard: PocketUniAccessGuard,
    private val serviceController: PocketUniGrabForegroundServiceController,
    private val timeProvider: TimeProvider,
    private val dispatchers: DispatcherProvider,
    @param:ApplicationScope private val appScope: CoroutineScope,
) : PocketUniGrabForegroundCoordinator {
    private val stateMutex = Mutex()
    private val reconcileComplete = CompletableDeferred<Unit>()
    private val activeMonitors = ConcurrentHashMap<String, ActiveGrabMonitor>()
    private val discoveredActivitiesByTask = ConcurrentHashMap<String, MutableSet<Long>>()
    private val mutableServiceStatus = MutableStateFlow(PocketUniGrabServiceStatus())
    override val serviceStatus: StateFlow<PocketUniGrabServiceStatus> = mutableServiceStatus.asStateFlow()

    init {
        appScope.launch(dispatchers.io) {
            try {
                reconcileStaleRunningTasks()
            } finally {
                reconcileComplete.complete(Unit)
            }
        }
        appScope.launch(dispatchers.io) {
            accessGuard.observeAllowed().collect { allowed ->
                if (!allowed) {
                    reconcileComplete.await()
                    stopAllTasks(reason = PocketUniGrabMessageCodec.STOPPED_ACCESS_REVOKED)
                }
            }
        }
        appScope.launch(dispatchers.io) {
            accountRepository.observeAccounts().collect { accounts ->
                reconcileComplete.await()
                val validIds = accounts.mapTo(HashSet()) { it.id }
                stopOrphanedAccountTasks(validIds)
            }
        }
        appScope.launch(dispatchers.io) {
            gateway.jobEvents.collect { engineEvent ->
                val accountId = engineEvent.accountId ?: return@collect
                val task = grabTaskDao.getByAccountAndJobId(accountId, engineEvent.event.jobId) ?: return@collect
                applyJobEvent(task.id, engineEvent.event)
            }
        }
    }

    fun observeTasks(accountId: String): Flow<List<PocketUniGrabTaskEntity>> = grabTaskDao.observeByAccount(accountId)

    fun observeTaskEvents(taskId: String): Flow<List<PocketUniGrabEventEntity>> = grabEventDao.observeByTask(taskId)

    /** 启动新的自动抢活动任务并开启事件监听与前台保活。 */
    suspend fun startGrabTask(
        accountId: String,
        title: String,
        params: PuGrabJobParamsDto,
    ): AppResult<PocketUniGrabTaskEntity> {
        reconcileComplete.await()
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val account = accountRepository.ensureSessionReady(
            accountId = accountId,
            requireAutoReloginCredentials = true,
        ) ?: return AppResult.Failure(
            DomainError.Unauthorized(
                PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_LOGIN_REQUIRED, ""),
            ),
        )

        val started = gateway.startGrabJob(accountId, params, account.device)
        if (started is AppResult.Failure) return started
        val jobInfo = (started as AppResult.Success).data
        if (!currentCoroutineContext().isActive) {
            withContext(NonCancellable) {
                runCatching { gateway.stopGrabJob(accountId, jobInfo.jobId) }
            }
            throw CancellationException("Grab task start cancelled before persistence")
        }

        val taskEntity = buildNewTaskEntity(accountId, jobInfo.jobId, title, params)
        val persisted = runCatching {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    grabTaskDao.upsert(taskEntity)
                }
                refreshServiceStatus()
                launchFallbackPoller(taskEntity)
            }
        }
        persisted.onFailure { err ->
            withContext(NonCancellable) {
                runCatching { gateway.stopGrabJob(accountId, jobInfo.jobId) }
            }
            throw err
        }
        return AppResult.Success(taskEntity)
    }

    /** 停止单个正在运行的抢活动任务。 */
    suspend fun stopTask(taskId: String, reason: String = PocketUniGrabMessageCodec.STOPPED_MANUAL): AppResult<Unit> {
        val task = grabTaskDao.getById(taskId) ?: return AppResult.Success(Unit)
        activeMonitors.remove(taskId)?.job?.cancel()
        discoveredActivitiesByTask.remove(taskId)
        if (task.status == PocketUniGrabTaskStatus.RUNNING) {
            runCatching { gateway.stopGrabJob(task.accountId, task.jobId) }
            stateMutex.withLock {
                val latest = grabTaskDao.getById(taskId) ?: return@withLock
                if (latest.status == PocketUniGrabTaskStatus.RUNNING) {
                    grabTaskDao.upsert(
                        latest.copy(
                            status = PocketUniGrabTaskStatus.CANCELLED,
                            lastMessage = reason,
                            updatedAtMs = timeProvider.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        refreshServiceStatus()
        return AppResult.Success(Unit)
    }

    /** 停止指定账号关联的全部运行中抢活动任务（移除账号前调用）。 */
    suspend fun stopTasksForAccount(
        accountId: String,
        reason: String = PocketUniGrabMessageCodec.STOPPED_ACCOUNT_REMOVED,
    ) {
        activeMonitors.entries.filter { it.value.accountId == accountId }.forEach { entry ->
            if (activeMonitors.remove(entry.key, entry.value)) {
                entry.value.job.cancel()
            }
            discoveredActivitiesByTask.remove(entry.key)
        }
        val running = grabTaskDao.getRunning().filter { it.accountId == accountId }
        for (task in running) {
            runCatching { gateway.stopGrabJob(task.accountId, task.jobId) }
            stateMutex.withLock {
                val latest = grabTaskDao.getById(task.id) ?: return@withLock
                if (latest.status == PocketUniGrabTaskStatus.RUNNING) {
                    grabTaskDao.upsert(
                        latest.copy(
                            status = PocketUniGrabTaskStatus.CANCELLED,
                            lastMessage = reason,
                            updatedAtMs = timeProvider.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        refreshServiceStatus()
    }

    override suspend fun stopAllTasks(reason: String, isSystemTimeout: Boolean) {
        val running = grabTaskDao.getRunning()
        val effectiveReason = if (isSystemTimeout) PocketUniGrabMessageCodec.STOPPED_SYSTEM_TIMEOUT else reason
        for (task in running) {
            activeMonitors.remove(task.id)?.job?.cancel()
            discoveredActivitiesByTask.remove(task.id)
            runCatching { gateway.stopGrabJob(task.accountId, task.jobId) }
            stateMutex.withLock {
                val latest = grabTaskDao.getById(task.id) ?: return@withLock
                if (latest.status == PocketUniGrabTaskStatus.RUNNING) {
                    grabTaskDao.upsert(
                        latest.copy(
                            status = PocketUniGrabTaskStatus.CANCELLED,
                            lastMessage = effectiveReason,
                            updatedAtMs = timeProvider.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        refreshServiceStatus()
    }

    /** 删除已结束的历史抢活动记录及事件明细。 */
    suspend fun deleteTask(taskId: String) {
        val task = grabTaskDao.getById(taskId) ?: return
        if (task.status == PocketUniGrabTaskStatus.RUNNING) {
            stopTask(taskId)
        }
        discoveredActivitiesByTask.remove(taskId)
        grabEventDao.deleteByTask(taskId)
        grabTaskDao.deleteById(taskId)
    }

    suspend fun clearFinishedTasks() {
        grabTaskDao.deleteFinished()
        grabEventDao.pruneOrphans()
    }

    private suspend fun stopOrphanedAccountTasks(validAccountIds: Set<String>) {
        var changed = false
        for ((taskId, monitor) in activeMonitors.entries.toList()) {
            if (monitor.accountId !in validAccountIds && activeMonitors.remove(taskId, monitor)) {
                monitor.job.cancel()
                discoveredActivitiesByTask.remove(taskId)
                changed = true
            }
        }
        val orphanedRunning = grabTaskDao.getRunning().filter { it.accountId !in validAccountIds }
        for (task in orphanedRunning) {
            changed = true
            runCatching { gateway.stopGrabJob(task.accountId, task.jobId) }
            stateMutex.withLock {
                val latest = grabTaskDao.getById(task.id) ?: return@withLock
                if (latest.status == PocketUniGrabTaskStatus.RUNNING) {
                    grabTaskDao.upsert(
                        latest.copy(
                            status = PocketUniGrabTaskStatus.CANCELLED,
                            lastMessage = PocketUniGrabMessageCodec.STOPPED_ACCOUNT_REMOVED,
                            updatedAtMs = timeProvider.currentTimeMillis(),
                        ),
                    )
                }
            }
        }
        if (changed) {
            refreshServiceStatus()
        }
    }

    private fun launchFallbackPoller(task: PocketUniGrabTaskEntity) {
        activeMonitors.remove(task.id)?.job?.cancel()
        val monitorJob = appScope.launch(dispatchers.io) {
            var afterSeq = 0L
            var keepPolling = true
            while (isActive && keepPolling) {
                val current = grabTaskDao.getById(task.id)
                if (current == null || current.status != PocketUniGrabTaskStatus.RUNNING) {
                    keepPolling = false
                } else {
                    val pollOutcome = pollTaskStep(task, afterSeq)
                    afterSeq = pollOutcome.nextSeq
                    keepPolling = pollOutcome.shouldContinue
                }
            }
            activeMonitors.remove(task.id)
            discoveredActivitiesByTask.remove(task.id)
            refreshServiceStatus()
        }
        activeMonitors[task.id] = ActiveGrabMonitor(accountId = task.accountId, job = monitorJob)
    }

    private data class PollStepOutcome(val nextSeq: Long, val shouldContinue: Boolean)

    private suspend fun pollTaskStep(task: PocketUniGrabTaskEntity, afterSeq: Long): PollStepOutcome =
        when (val poll = gateway.pollGrabEvents(task.accountId, task.jobId, afterSeq, POLL_WAIT_MS)) {
            is AppResult.Success -> {
                var latestSeq = afterSeq
                for (ev in poll.data.events) {
                    applyJobEvent(task.id, ev)
                    latestSeq = maxOf(latestSeq, ev.seq)
                }
                if (poll.data.lastSeq > latestSeq) {
                    latestSeq = poll.data.lastSeq
                }
                if (poll.data.done) {
                    finalizeIfStillRunning(task.id, poll.data.status)
                    PollStepOutcome(latestSeq, shouldContinue = false)
                } else {
                    if (poll.data.events.isEmpty()) {
                        delay(POLL_EMPTY_BACKOFF_MS)
                    }
                    PollStepOutcome(latestSeq, shouldContinue = true)
                }
            }
            is AppResult.Failure -> {
                if (poll.error is DomainError.NotFound) {
                    finalizeIfStillRunning(task.id, "cancelled")
                    PollStepOutcome(afterSeq, shouldContinue = false)
                } else {
                    delay(POLL_ERROR_RETRY_MS)
                    PollStepOutcome(afterSeq, shouldContinue = true)
                }
            }
        }

    private suspend fun applyJobEvent(taskId: String, event: PuJobEventDto) {
        val payload = event.payload?.let { elem ->
            runCatching { gateway.json.decodeFromJsonElement<PuGrabEventPayloadDto>(elem) }.getOrNull()
        }
        val nowMs = timeProvider.currentTimeMillis()
        var updatedRunningState = false
        stateMutex.withLock {
            val current = grabTaskDao.getById(taskId) ?: return@withLock
            val eventMessage = resolveEventMessage(event, payload)
            val eventError = payload?.error.orEmpty().ifBlank { event.error?.message.orEmpty() }
            val insertedId = grabEventDao.insert(
                PocketUniGrabEventEntity(
                    taskId = taskId,
                    seq = event.seq,
                    eventType = event.type,
                    activityId = payload?.activityId ?: 0L,
                    activityName = payload?.name.orEmpty(),
                    message = eventMessage,
                    error = eventError,
                    createdAtMs = nowMs,
                ),
            )
            if (insertedId == -1L) return@withLock
            if (current.status != PocketUniGrabTaskStatus.RUNNING) {
                if (event.seq > current.lastSeq) {
                    grabTaskDao.upsert(current.copy(lastSeq = event.seq))
                }
                return@withLock
            }
            val updated = buildUpdatedTask(current, event, payload, eventMessage, eventError, nowMs)
            grabTaskDao.upsert(updated)
            updatedRunningState = true
            if (updated.status != PocketUniGrabTaskStatus.RUNNING) {
                discoveredActivitiesByTask.remove(taskId)
            }
        }
        if (updatedRunningState) {
            refreshServiceStatus()
        }
    }

    private fun buildNewTaskEntity(
        accountId: String,
        jobId: String,
        title: String,
        params: PuGrabJobParamsDto,
    ): PocketUniGrabTaskEntity {
        val nowMs = timeProvider.currentTimeMillis()
        return PocketUniGrabTaskEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            jobId = jobId,
            title = title.trim().ifEmpty { buildDefaultTaskTitle(params) },
            paramsJson = gateway.json.encodeToString(PuGrabJobParamsDto.serializer(), params),
            dryRun = params.dryRun,
            status = PocketUniGrabTaskStatus.RUNNING,
            lastMessage = if (params.dryRun) {
                PocketUniGrabMessageCodec.MONITORING_DRY_RUN
            } else {
                PocketUniGrabMessageCodec.MONITORING_WAITING
            },
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
        )
    }

    private fun buildUpdatedTask(
        current: PocketUniGrabTaskEntity,
        event: PuJobEventDto,
        payload: PuGrabEventPayloadDto?,
        eventMessage: String,
        eventError: String,
        nowMs: Long,
    ): PocketUniGrabTaskEntity {
        val summary = payload?.summary
        val nextDiscovered = summary?.discovered ?: trackDiscoveredActivity(current, event.type, payload)
        return current.copy(
            status = resolveNextGrabStatus(current.status, event),
            discovered = nextDiscovered,
            scheduled = summary?.scheduled ?: (current.scheduled + eventCountDelta(event.type, "scheduled")),
            joined = summary?.joined ?: (current.joined + eventCountDelta(event.type, "joined")),
            failed = summary?.failed ?: (current.failed + computeFailedDelta(event.type, payload)),
            skipped = summary?.skipped ?: (current.skipped + eventCountDelta(event.type, "skipped")),
            attempts = summary?.attempts ?: (current.attempts + computeAttemptDelta(event.type)),
            lastSeq = maxOf(current.lastSeq, event.seq),
            lastMessage = eventMessage.ifBlank { eventError.ifBlank { current.lastMessage } },
            updatedAtMs = nowMs,
        )
    }

    private fun trackDiscoveredActivity(
        current: PocketUniGrabTaskEntity,
        eventType: String,
        payload: PuGrabEventPayloadDto?,
    ): Int {
        val activityId = payload?.activityId ?: 0L
        if (activityId <= 0L || eventType !in DISCOVERED_EVENT_TYPES) return current.discovered
        val set = discoveredActivitiesByTask.computeIfAbsent(current.id) { ConcurrentHashMap.newKeySet() }
        set.add(activityId)
        return maxOf(current.discovered, set.size)
    }

    private suspend fun finalizeIfStillRunning(taskId: String, remoteStatus: String) {
        stateMutex.withLock {
            val current = grabTaskDao.getById(taskId) ?: return@withLock
            if (current.status != PocketUniGrabTaskStatus.RUNNING) return@withLock
            val nextStatus = when (remoteStatus.lowercase()) {
                "completed" -> PocketUniGrabTaskStatus.COMPLETED
                "cancelled" -> PocketUniGrabTaskStatus.CANCELLED
                else -> PocketUniGrabTaskStatus.FAILED
            }
            discoveredActivitiesByTask.remove(taskId)
            grabTaskDao.upsert(
                current.copy(
                    status = nextStatus,
                    updatedAtMs = timeProvider.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun reconcileStaleRunningTasks() {
        var reconciled = false
        stateMutex.withLock {
            val running = grabTaskDao.getRunning()
            if (running.isEmpty()) return@withLock
            reconciled = true
            val nowMs = timeProvider.currentTimeMillis()
            for (task in running) {
                grabTaskDao.upsert(
                    task.copy(
                        status = PocketUniGrabTaskStatus.CANCELLED,
                        lastMessage = PocketUniGrabMessageCodec.STOPPED_APP_RESTARTED,
                        updatedAtMs = nowMs,
                    ),
                )
            }
        }
        if (reconciled) {
            refreshServiceStatus()
        }
    }

    private suspend fun refreshServiceStatus() {
        val running = grabTaskDao.getRunning()
        val status = if (running.isEmpty()) {
            PocketUniGrabServiceStatus()
        } else {
            PocketUniGrabServiceStatus(
                activeTaskCount = running.size,
                primaryTaskTitle = running.first().title,
                joinedCount = running.sumOf { it.joined },
                attemptsCount = running.sumOf { it.attempts },
                latestSummary = running.first().lastMessage,
            )
        }
        mutableServiceStatus.value = status
        if (running.isNotEmpty()) {
            serviceController.ensureRunning()
        } else {
            serviceController.stopIfIdle()
        }
    }

    private fun resolveEventMessage(event: PuJobEventDto, payload: PuGrabEventPayloadDto?): String {
        val explicit = payload?.message.orEmpty().trim()
        if (explicit.isNotEmpty()) return explicit
        return STATIC_EVENT_CODES[event.type] ?: when (event.type) {
            "clock_calibrated" -> PocketUniGrabMessageCodec.eventClockCalibrated(payload?.offsetMs ?: 0L)
            "attempt_failed" -> PocketUniGrabMessageCodec.eventAttemptFailed(payload?.attempt ?: 1)
            "job_failed" -> event.error?.message.orEmpty().ifBlank { PocketUniGrabMessageCodec.EVENT_JOB_FAILED }
            else -> ""
        }
    }

    private fun buildDefaultTaskTitle(params: PuGrabJobParamsDto): String = when {
        params.ids.size == 1 -> PocketUniGrabMessageCodec.titleSingle(params.ids.first())
        params.ids.size > 1 -> PocketUniGrabMessageCodec.titleMulti(params.ids.size)
        params.titleContains.isNotEmpty() -> PocketUniGrabMessageCodec.titleKeywords(
            params.titleContains.joinToString(" / "),
        )
        else -> PocketUniGrabMessageCodec.TITLE_ALL
    }

    private companion object {
        const val POLL_WAIT_MS = 5_000L
        const val POLL_EMPTY_BACKOFF_MS = 100L
        const val POLL_ERROR_RETRY_MS = 1_500L
        val DISCOVERED_EVENT_TYPES = setOf("scheduled", "skipped", "material_required", "joined", "dry_run")
        val STATIC_EVENT_CODES = mapOf(
            "scheduled" to PocketUniGrabMessageCodec.EVENT_SCHEDULED,
            "joined" to PocketUniGrabMessageCodec.EVENT_JOINED,
            "dry_run" to PocketUniGrabMessageCodec.EVENT_DRY_RUN,
            "skipped" to PocketUniGrabMessageCodec.EVENT_SKIPPED,
            "material_required" to PocketUniGrabMessageCodec.EVENT_MATERIAL_REQUIRED,
            "failed" to PocketUniGrabMessageCodec.EVENT_FAILED,
            "completed" to PocketUniGrabMessageCodec.EVENT_COMPLETED,
            "cancelled" to PocketUniGrabMessageCodec.EVENT_CANCELLED,
        )
    }
}

private fun resolveNextGrabStatus(currentStatus: String, event: PuJobEventDto): String = when {
    !event.terminal -> currentStatus
    event.type == "completed" -> PocketUniGrabTaskStatus.COMPLETED
    event.type == "cancelled" -> PocketUniGrabTaskStatus.CANCELLED
    else -> PocketUniGrabTaskStatus.FAILED
}

private fun eventCountDelta(actualType: String, targetType: String): Int = if (actualType == targetType) 1 else 0

private fun computeFailedDelta(eventType: String, payload: PuGrabEventPayloadDto?): Int = when {
    eventType == "material_required" -> 1
    eventType == "failed" && (payload?.attempt ?: 0) > 0 -> 1
    else -> 0
}

private fun computeAttemptDelta(eventType: String): Int =
    if (eventType == "attempt_failed" || eventType == "joined") 1 else 0
