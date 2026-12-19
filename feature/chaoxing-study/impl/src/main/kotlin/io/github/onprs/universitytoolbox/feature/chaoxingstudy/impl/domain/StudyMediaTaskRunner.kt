package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxChapter
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseListResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseSnapshot
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseStructureHint
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxDocumentExecuteResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxMediaStepResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxPacingConfig
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxSession
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxTaskCheckResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxTaskRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
private data class CxMediaPlanHeader(
    @SerialName("duration_sec")
    val durationSec: Int = 0,
    @SerialName("current_position_sec")
    val currentPositionSec: Int = 0,
    val passed: Boolean = false,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

/**
 * 音视频断点推进、文档考核执行与平台独立核验执行器。
 */
@Singleton
class StudyMediaTaskRunner @Inject constructor(
    private val nativeGateway: NativeCoreGateway,
    private val sessionAssembler: StudySessionAssembler,
    private val storage: StudyPlanStorage,
    private val json: Json,
) {
    suspend fun listCourses(accountId: String): AppResult<CxCourseListResult> {
        val res = invokeWithSessionRepair(accountId) { session ->
            val params = buildJsonObject {
                put("session", json.encodeToJsonElement(session))
            }
            nativeGateway.invokeChaoxing<CxCourseListResult>("course.list", params)
        }
        if (res is AppResult.Success) {
            sessionAssembler.recordUpdatedSession(accountId, res.data.updatedSession)
        }
        return res
    }

    suspend fun discoverCourseSnapshot(
        accountId: String,
        courseRef: CxCourseRef,
        hint: CxCourseStructureHint?,
    ): AppResult<CxCourseSnapshot> {
        val res = invokeWithSessionRepair(accountId) { session ->
            val params = buildJsonObject {
                put("session", json.encodeToJsonElement(session))
                put("course", json.encodeToJsonElement(courseRef))
                if (hint != null) {
                    put("hint", json.encodeToJsonElement(hint))
                }
            }
            nativeGateway.invokeChaoxing<CxCourseSnapshot>("course.discover", params)
        }
        if (res is AppResult.Success) {
            sessionAssembler.recordUpdatedSession(accountId, res.data.updatedSession)
        }
        return res
    }

    suspend fun updatePacing(pacing: CxPacingConfig): AppResult<Unit> = nativeGateway.updateChaoxingPacing(pacing)

    fun encodeChapters(chapters: List<CxChapter>): String = json.encodeToString(chapters)

    fun decodeChapters(chaptersJson: String): List<CxChapter> =
        runCatching { json.decodeFromString<List<CxChapter>>(chaptersJson) }.getOrDefault(emptyList())

    /** 带一次自动会话续期重试的学习通调用包装器（仅用于幂等读取/准备请求）。 */
    suspend fun <T> invokeWithSessionRepair(
        accountId: String,
        block: suspend (CxSession) -> AppResult<T>,
    ): AppResult<T> {
        val session = when (val s = sessionAssembler.getOrBuildSession(accountId)) {
            is AppResult.Success -> s.data
            is AppResult.Failure -> return s
        }
        val first = block(session)
        if (first is AppResult.Success) return first
        val err = StudyNativeErrorCodec.decode((first as AppResult.Failure).error.message)
        if (err.failureClass == "identity_invalid") {
            val repaired = sessionAssembler.repairAndReloadSession(accountId)
            if (repaired is AppResult.Success) {
                return block(repaired.data)
            }
        }
        return first
    }

    /**
     * 音视频执行入口：
     * - 每次启动或从暂停/超时恢复均重新调用 `media.prepare`，基于服务端已存 `playTime` 生成全新 `StartedAt`/`DeadlineAt`
     *   与新鲜 `dtoken`，杜绝过期 `MediaPlan` 引发的 `media.budget_exceeded` 或暂停跳步风控；
     * - 末尾到达 `duration` 且通过时补发一次 `event = 4` 播放结束事件；
     * - 当 `next_report_after_ms <= 0` 时直接进入独立平台核验，不强行延迟越过截止时间。
     */
    suspend fun executeMediaTask(task: StudyTaskEntity, shouldContinue: () -> Boolean = { true }): AppResult<Unit> {
        val prepRes = prepareFreshMediaState(task)
        if (prepRes is AppResult.Failure) return prepRes
        var (session, planElem, header) = (prepRes as AppResult.Success).data
        val durationSec = header.durationSec.takeIf { it > 0 } ?: task.durationSec
        if (header.passed) {
            return verifyAfterExecutionAsUnit(task)
        }
        return runMediaStepLoop(task, session, planElem, durationSec, shouldContinue)
    }

    /** 执行文档任务点学习进度上报，并在必要时触发独立平台核验。 */
    suspend fun executeDocumentTask(task: StudyTaskEntity): AppResult<Unit> {
        val docRes = invokeWithSessionRepair(task.accountId) { session ->
            val params = buildJsonObject {
                put("session", json.encodeToJsonElement(session))
                put("task", json.encodeToJsonElement(task.toCxTaskRef()))
            }
            nativeGateway.invokeChaoxing<CxDocumentExecuteResult>("document.execute", params)
        }
        if (docRes is AppResult.Failure) return docRes
        val data = (docRes as AppResult.Success).data
        sessionAssembler.recordUpdatedSession(task.accountId, data.updatedSession)
        val directConfirm = data.platformCompletion?.let { it.status == "confirmed" && it.passed } ?: false
        return if (directConfirm) {
            val nowMs = storage.timeProvider.currentTimeMillis()
            storage.taskDao.upsert(
                task.copy(
                    status = StudyTaskStatus.COMPLETED,
                    failureClass = "",
                    failureDetail = "文档考核点已完成",
                    verifiedAtMs = nowMs,
                    updatedAtMs = nowMs,
                ),
            )
            AppResult.Success(Unit)
        } else {
            verifyAfterExecutionAsUnit(task)
        }
    }

    /** 对单个任务执行独立平台只读核验（`task.check`）。 */
    suspend fun verifyTaskStatus(taskId: String): AppResult<Boolean> {
        val task = storage.taskDao.getById(taskId)
            ?: return AppResult.Failure(DomainError.NotFound("未找到目标任务"))
        val checkRes = invokeWithSessionRepair(task.accountId) { session ->
            val params = buildJsonObject {
                put("session", json.encodeToJsonElement(session))
                put("task", json.encodeToJsonElement(task.toCxTaskRef()))
            }
            nativeGateway.invokeChaoxing<CxTaskCheckResult>("task.check", params)
        }
        if (checkRes is AppResult.Failure) return checkRes
        val data = (checkRes as AppResult.Success).data
        sessionAssembler.recordUpdatedSession(task.accountId, data.updatedSession)
        val confirmedPassed = data.check.status == "confirmed" && data.check.passed
        val nowMs = storage.timeProvider.currentTimeMillis()
        storage.taskDao.upsert(
            task.copy(
                status = if (confirmedPassed) StudyTaskStatus.COMPLETED else task.status,
                playedSec = data.check.playTimeSeconds?.toInt() ?: task.playedSec,
                failureClass = if (confirmedPassed) "" else task.failureClass,
                failureDetail = if (confirmedPassed) "平台独立核验已确认通过" else data.check.note,
                verifiedAtMs = if (confirmedPassed) nowMs else task.verifiedAtMs,
                updatedAtMs = nowMs,
            ),
        )
        return AppResult.Success(confirmedPassed)
    }

    /** 执行完成后的强制核验步骤：仅确认通过才归位为 COMPLETED；返回平台是否确认通过，不回退最新播放进度。 */
    suspend fun verifyAfterExecution(task: StudyTaskEntity): AppResult<Boolean> {
        val latest = storage.taskDao.getById(task.taskId) ?: task
        storage.taskDao.updateExecutionState(
            taskId = latest.taskId,
            status = StudyTaskStatus.VERIFYING,
            playedSec = latest.playedSec,
            mediaPlanJson = null,
            failureClass = "",
            failureDetail = "正在执行平台独立核验",
            updatedAtMs = storage.timeProvider.currentTimeMillis(),
        )
        return when (val verifyRes = verifyTaskStatus(latest.taskId)) {
            is AppResult.Failure -> verifyRes
            is AppResult.Success -> {
                if (!verifyRes.data) {
                    val refreshed = storage.taskDao.getById(latest.taskId) ?: latest
                    storage.taskDao.updateExecutionState(
                        taskId = refreshed.taskId,
                        status = StudyTaskStatus.FAILED,
                        playedSec = refreshed.playedSec,
                        mediaPlanJson = null,
                        failureClass = "unconfirmed",
                        failureDetail = "平台独立核验尚未确认通过，可稍后点击核验或重试",
                        updatedAtMs = storage.timeProvider.currentTimeMillis(),
                    )
                }
                AppResult.Success(verifyRes.data)
            }
        }
    }

    private suspend fun verifyAfterExecutionAsUnit(task: StudyTaskEntity): AppResult<Unit> =
        when (val res = verifyAfterExecution(task)) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> res
        }

    private suspend fun runMediaStepLoop(
        task: StudyTaskEntity,
        initialSession: CxSession,
        initialPlan: JsonElement,
        durationSec: Int,
        shouldContinue: () -> Boolean,
    ): AppResult<Unit> {
        var session = initialSession
        var planElem = initialPlan
        var eventCode = EVENT_PLAY_START
        var finished = false
        while (!finished && shouldContinue()) {
            val stepRes = performMediaStepWithRepair(task.accountId, session, planElem, eventCode, positionSec = null)
            if (stepRes is AppResult.Failure) return stepRes
            val (nextSession, data) = (stepRes as AppResult.Success).data
            session = nextSession
            planElem = data.plan ?: planElem
            val playedSec = data.observation.positionSeconds?.toInt() ?: task.playedSec
            if (shouldContinue()) {
                persistMediaCheckpoint(task, planElem, playedSec)
            }
            if (data.completed || data.passed) {
                val endRes = sendEndEventIfAtDuration(task.accountId, session, planElem, playedSec, durationSec)
                if (endRes is AppResult.Failure) return endRes
                finished = true
            } else if (data.nextReportAfterMs <= 0L) {
                finished = true
            } else {
                eventCode = EVENT_PLAY_TICK
                delay(data.nextReportAfterMs.coerceAtMost(MAX_STEP_WAIT_MS))
            }
        }
        return if (shouldContinue()) verifyAfterExecutionAsUnit(task) else AppResult.Success(Unit)
    }

    private suspend fun sendEndEventIfAtDuration(
        accountId: String,
        session: CxSession,
        planElem: JsonElement,
        playedSec: Int,
        durationSec: Int,
    ): AppResult<Unit> {
        if (durationSec <= 0 || playedSec < durationSec) return AppResult.Success(Unit)
        val endRes = performMediaStepWithRepair(
            accountId = accountId,
            session = session,
            planElem = planElem,
            eventCode = EVENT_PLAY_END,
            positionSec = durationSec,
        )
        return when (endRes) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> endRes
        }
    }

    private suspend fun prepareFreshMediaState(
        task: StudyTaskEntity,
    ): AppResult<Triple<CxSession, JsonElement, CxMediaPlanHeader>> =
        invokeWithSessionRepair(task.accountId) { activeSession ->
            when (val prepRes = prepareMediaPlan(task, activeSession)) {
                is AppResult.Failure -> prepRes
                is AppResult.Success -> {
                    val header = runCatching {
                        json.decodeFromJsonElement<CxMediaPlanHeader>(prepRes.data)
                    }.getOrDefault(CxMediaPlanHeader())
                    header.updatedSession?.let { updated ->
                        sessionAssembler.recordUpdatedSession(task.accountId, updated)
                    }
                    val resolvedSession = header.updatedSession ?: activeSession
                    AppResult.Success(Triple(resolvedSession, prepRes.data, header))
                }
            }
        }

    private suspend fun prepareMediaPlan(task: StudyTaskEntity, session: CxSession): AppResult<JsonElement> {
        val params = buildJsonObject {
            put("session", json.encodeToJsonElement(session))
            put("task", json.encodeToJsonElement(task.toCxTaskRef()))
            put("task_kind", task.kind)
            if (task.durationSec > 0) {
                put("media_duration_seconds", task.durationSec.toDouble())
            }
        }
        return nativeGateway.invokeChaoxingRaw("media.prepare", params)
    }

    private suspend fun performMediaStepWithRepair(
        accountId: String,
        session: CxSession,
        planElem: JsonElement,
        eventCode: Int,
        positionSec: Int?,
    ): AppResult<Pair<CxSession, CxMediaStepResult>> {
        val first = invokeMediaStep(session, planElem, eventCode, positionSec)
        if (first is AppResult.Success) {
            val nextSession = first.data.updatedSession ?: session
            sessionAssembler.recordUpdatedSession(accountId, first.data.updatedSession)
            return AppResult.Success(nextSession to first.data)
        }
        val parsed = StudyNativeErrorCodec.decode((first as AppResult.Failure).error.message)
        if (parsed.failureClass != "identity_invalid") {
            return first
        }
        val repaired = sessionAssembler.repairAndReloadSession(accountId)
        if (repaired is AppResult.Failure) return first
        val retriedSession = (repaired as AppResult.Success).data
        return when (val second = invokeMediaStep(retriedSession, planElem, eventCode, positionSec)) {
            is AppResult.Failure -> second
            is AppResult.Success -> {
                val nextSession = second.data.updatedSession ?: retriedSession
                sessionAssembler.recordUpdatedSession(accountId, second.data.updatedSession)
                AppResult.Success(nextSession to second.data)
            }
        }
    }

    private suspend fun invokeMediaStep(
        session: CxSession,
        planElem: JsonElement,
        eventCode: Int,
        positionSec: Int?,
    ): AppResult<CxMediaStepResult> {
        val params = buildJsonObject {
            put("session", json.encodeToJsonElement(session))
            put("plan", planElem)
            put("event", eventCode)
            if (positionSec != null) {
                put("position_sec", positionSec)
            }
        }
        return nativeGateway.invokeChaoxing<CxMediaStepResult>("media.step", params)
    }

    private suspend fun persistMediaCheckpoint(task: StudyTaskEntity, planElem: JsonElement, playedSec: Int) {
        storage.taskDao.updateExecutionState(
            taskId = task.taskId,
            status = StudyTaskStatus.RUNNING,
            playedSec = playedSec,
            mediaPlanJson = json.encodeToString(JsonElement.serializer(), planElem),
            failureClass = "",
            failureDetail = "",
            updatedAtMs = storage.timeProvider.currentTimeMillis(),
        )
    }

    private fun StudyTaskEntity.toCxTaskRef(): CxTaskRef = CxTaskRef(
        cardIndex = cardIndex,
        course = CxCourseRef(courseId = courseId, classId = clazzId, cpi = cpi),
        chapterId = chapterId,
        objectId = objectId,
        taskPointId = jobId,
    )

    private companion object {
        const val EVENT_PLAY_START = 3
        const val EVENT_PLAY_TICK = 0
        const val EVENT_PLAY_END = 4
        const val MAX_STEP_WAIT_MS = 300_000L
    }
}
