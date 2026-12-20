package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxSession
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxTaskRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxWorkAnswer
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxWorkQuestion
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxWorkReadResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxWorkSubmitResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuQuestionInput
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyWorkDraftDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyWorkDraftEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
private data class CxWorkPrepareSubmitResult(
    val endpoint: String = "",
    val referer: String = "",
    val fingerprint: String = "",
    val form: Map<String, List<String>> = emptyMap(),
    @SerialName("already_submitted")
    val alreadySubmitted: Boolean = false,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

/**
 * 章节测验端到端编排器：
 * - 读取测验试卷（必要时检查并加载外置动态字形参考库）；
 * - 通过 [TikuRepository] 完成精确缓存查询 / 多模态大模型求解 + `work.map_answer` 确定性映射；
 * - 支持「人工审阅确认」与「全自动提交」双模式，单题清除缓存重查与防重放两阶段提交。
 */
@Singleton
class StudyWorkCoordinator @Inject constructor(
    private val nativeGateway: NativeCoreGateway,
    private val sessionAssembler: StudySessionAssembler,
    private val secretFontAssetManager: SecretFontAssetManager,
    private val tikuRepository: TikuRepository,
    private val accessGuard: StudyAccessGuard,
    private val taskDao: StudyTaskDao,
    private val draftDao: StudyWorkDraftDao,
    private val json: Json,
    private val timeProvider: TimeProvider,
) {
    fun observeTask(taskId: String): Flow<StudyTaskEntity?> = taskDao.observeById(taskId)

    fun observeDrafts(taskId: String): Flow<List<StudyWorkDraftEntity>> = draftDao.observeByTask(taskId)

    suspend fun clearDraftsForTask(taskId: String) {
        draftDao.deleteByTask(taskId)
    }

    fun decodeMappedValues(raw: String): List<String> = decodeValues(raw)

    /** 执行单个测验任务点的读卷、求解与（按提交模式决定）自动提交。 */
    suspend fun executeQuizTask(
        task: StudyTaskEntity,
        submitMode: String,
        tikuGate: DynamicConcurrencyGate,
        onVerifyAfterSubmit: suspend (StudyTaskEntity) -> AppResult<Boolean>,
    ): AppResult<String> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val readResult = readWorkWithFontRetry(task)
        if (readResult is AppResult.Failure) return readResult
        val sheet = (readResult as AppResult.Success).data.sheet
        return when {
            sheet.submitted -> verifyPostSubmission(task, onVerifyAfterSubmit, totalCount = 0)
            sheet.questions.isEmpty() -> AppResult.Failure(DomainError.Validation("测验试卷未解析到可作答题目"))
            else -> solveAndFinalizeQuiz(
                task = task,
                fingerprint = sheet.fingerprint,
                questions = sheet.questions,
                submitMode = submitMode,
                tikuGate = tikuGate,
                onVerifyAfterSubmit = onVerifyAfterSubmit,
            )
        }
    }

    private suspend fun solveAndFinalizeQuiz(
        task: StudyTaskEntity,
        fingerprint: String,
        questions: List<CxWorkQuestion>,
        submitMode: String,
        tikuGate: DynamicConcurrencyGate,
        onVerifyAfterSubmit: suspend (StudyTaskEntity) -> AppResult<Boolean>,
    ): AppResult<String> {
        taskDao.upsert(
            task.copy(
                workFingerprint = fingerprint,
                status = StudyTaskStatus.RUNNING,
                updatedAtMs = timeProvider.currentTimeMillis(),
            ),
        )
        val drafts = solveAllQuestions(task, fingerprint, questions, tikuGate)
        draftDao.deleteByTask(task.taskId)
        draftDao.upsertAll(drafts)

        val unresolvedCount = drafts.count { draft ->
            draft.errorDetail.isNotBlank() || decodeValues(draft.mappedValuesJson).isEmpty()
        }
        return if (submitMode == WorkSubmitMode.REVIEW || unresolvedCount > 0) {
            markWaitingReview(task, drafts.size, unresolvedCount)
            AppResult.Success(StudyTaskStatus.WAITING_REVIEW)
        } else {
            commitWorkDrafts(task, fingerprint, drafts, onVerifyAfterSubmit)
        }
    }

    private suspend fun markWaitingReview(task: StudyTaskEntity, totalCount: Int, unresolvedCount: Int) {
        val detail = if (unresolvedCount > 0) {
            "有 $unresolvedCount 道题需人工核对或重查后再提交"
        } else {
            "已完成全部 $totalCount 题作答，等待人工审阅确认提交"
        }
        taskDao.updateExecutionState(
            taskId = task.taskId,
            status = StudyTaskStatus.WAITING_REVIEW,
            playedSec = totalCount,
            mediaPlanJson = null,
            failureClass = "",
            failureDetail = detail,
            updatedAtMs = timeProvider.currentTimeMillis(),
        )
    }

    /** 在测验审阅页对单道题目执行“清除缓存（含音频转写联动）并强制重查模型”。 */
    suspend fun requeryDraftQuestion(draftId: String): AppResult<StudyWorkDraftEntity> {
        val loaded = loadDraftContextForRequery(draftId)
        if (loaded is AppResult.Failure) return loaded
        val (draft, task, question) = (loaded as AppResult.Success).data
        draft.cacheEntryId?.takeIf { it.isNotBlank() }?.let { entryId ->
            tikuRepository.invalidateCacheEntry(entryId, reason = "user_requery")
        }
        val solveRes = tikuRepository.solveQuestion(
            question = question.toTikuInput(),
            cacheScopeKey = task.accountId,
            forceRefresh = true,
        )
        if (solveRes is AppResult.Failure) return solveRes
        val solveOutcome = (solveRes as AppResult.Success).data
        val mapped = mapAnswerDeterministic(question, solveOutcome.answer)
        val updated = buildRequeriedDraft(draft, solveOutcome, mapped)
        draftDao.upsert(updated)
        return AppResult.Success(updated)
    }

    private suspend fun loadDraftContextForRequery(
        draftId: String,
    ): AppResult<Triple<StudyWorkDraftEntity, StudyTaskEntity, CxWorkQuestion>> {
        val accessErr = accessGuard.requireAllowed()
        val draft = if (accessErr == null) draftDao.getById(draftId) else null
        val task = draft?.let { taskDao.getById(it.taskId) }
        val question = draft?.let { runCatching { json.decodeFromString<CxWorkQuestion>(it.questionJson) }.getOrNull() }
        return when {
            accessErr != null -> AppResult.Failure(accessErr)
            draft == null -> AppResult.Failure(DomainError.NotFound("未找到目标题目草稿"))
            task == null -> AppResult.Failure(DomainError.NotFound("未找到所属测验任务"))
            question == null -> AppResult.Failure(DomainError.Validation("题目快照损坏，无法重新查题"))
            else -> AppResult.Success(Triple(draft, task, question))
        }
    }

    private fun buildRequeriedDraft(
        draft: StudyWorkDraftEntity,
        solveOutcome: TikuSolveOutcome,
        mapped: AppResult<CxWorkAnswer>,
    ): StudyWorkDraftEntity = when (mapped) {
        is AppResult.Success -> draft.copy(
            rawAnswer = solveOutcome.answer,
            mappedValuesJson = encodeValues(mapped.data.values),
            answerSource = SOURCE_LLM,
            cacheEntryId = solveOutcome.cacheEntryId,
            totalTokens = solveOutcome.totalTokens,
            usageComplete = solveOutcome.usageComplete,
            errorDetail = "",
            updatedAtMs = timeProvider.currentTimeMillis(),
        )

        is AppResult.Failure -> draft.copy(
            rawAnswer = solveOutcome.answer,
            mappedValuesJson = encodeValues(emptyList()),
            answerSource = SOURCE_LLM,
            cacheEntryId = solveOutcome.cacheEntryId,
            totalTokens = solveOutcome.totalTokens,
            usageComplete = solveOutcome.usageComplete,
            errorDetail = StudyNativeErrorCodec.decode(mapped.error.message).detail,
            updatedAtMs = timeProvider.currentTimeMillis(),
        )
    }

    /** 人工编辑某道题的答案文本并即时重新执行确定性映射校验。 */
    suspend fun updateDraftManualAnswer(draftId: String, rawInput: String): AppResult<StudyWorkDraftEntity> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val draft = draftDao.getById(draftId)
            ?: return AppResult.Failure(DomainError.NotFound("未找到目标题目草稿"))
        val question = runCatching { json.decodeFromString<CxWorkQuestion>(draft.questionJson) }.getOrNull()
            ?: return AppResult.Failure(DomainError.Validation("题目快照损坏"))

        val trimmed = rawInput.trim()
        val mapped = mapAnswerDeterministic(question, trimmed)
        val updated = when (mapped) {
            is AppResult.Success -> draft.copy(
                rawAnswer = trimmed,
                mappedValuesJson = encodeValues(mapped.data.values),
                answerSource = SOURCE_MANUAL,
                errorDetail = "",
                updatedAtMs = timeProvider.currentTimeMillis(),
            )

            is AppResult.Failure -> draft.copy(
                rawAnswer = trimmed,
                mappedValuesJson = encodeValues(emptyList()),
                answerSource = SOURCE_MANUAL,
                errorDetail = StudyNativeErrorCodec.decode(mapped.error.message).detail,
                updatedAtMs = timeProvider.currentTimeMillis(),
            )
        }
        draftDao.upsert(updated)
        return AppResult.Success(updated)
    }

    /** 用户审阅完成后，按原试卷防重放指纹提交全部已映射答案并触发平台独立核验。 */
    suspend fun submitReviewedWork(
        taskId: String,
        onVerifyAfterSubmit: suspend (StudyTaskEntity) -> AppResult<Boolean>,
    ): AppResult<String> {
        val accessErr = accessGuard.requireAllowed()
        val task = if (accessErr == null) taskDao.getById(taskId) else null
        val drafts = if (task != null) draftDao.getByTask(taskId) else emptyList()
        val unresolved = drafts.count { decodeValues(it.mappedValuesJson).isEmpty() }
        val validationError = when {
            accessErr != null -> accessErr
            task == null -> DomainError.NotFound("未找到测验任务")
            task.status == StudyTaskStatus.SUBMISSION_UNKNOWN ->
                DomainError.Validation("该测验上次提交结果未确认，为防重复提交请先执行状态核验")
            drafts.isEmpty() -> DomainError.Validation("尚无测验答题记录，无法提交")
            unresolved > 0 -> DomainError.Validation("仍有 $unresolved 道题未映射出有效提交值，请先补全")
            else -> null
        }
        if (validationError != null) return AppResult.Failure(validationError)
        val validatedTask = requireNotNull(task)
        val fingerprint = validatedTask.workFingerprint?.takeIf { it.isNotBlank() }
            ?: drafts.first().sheetFingerprint
        return commitWorkDrafts(validatedTask, fingerprint, drafts, onVerifyAfterSubmit)
    }

    private suspend fun readWorkWithFontRetry(task: StudyTaskEntity): AppResult<CxWorkReadResult> {
        // 如果磁盘已有参考库，提前加载进内存以便加密测验无缝还原
        if (secretFontAssetManager.refreshStatus().isDownloaded) {
            secretFontAssetManager.ensureLoadedForQuiz()
        }
        val lease = when (val res = sessionAssembler.acquireSessionLease(task.accountId)) {
            is AppResult.Success -> res.data
            is AppResult.Failure -> return res
        }
        val first = invokeReadWork(lease.session, task)
        if (first is AppResult.Success) {
            sessionAssembler.recordUpdatedSession(
                task.accountId,
                first.data.updatedSession,
                originGeneration = lease.generation,
            )
            return first
        }
        val parsedErr = StudyNativeErrorCodec.decode((first as AppResult.Failure).error.message)
        if (parsedErr.failureClass == "identity_invalid") {
            val repaired = sessionAssembler.repairAndReloadSessionLease(task.accountId)
            if (repaired is AppResult.Success) {
                val retried = invokeReadWork(repaired.data.session, task)
                if (retried is AppResult.Success) {
                    sessionAssembler.recordUpdatedSession(
                        task.accountId,
                        retried.data.updatedSession,
                        originGeneration = repaired.data.generation,
                    )
                }
                return retried
            }
        }
        return first
    }

    private suspend fun invokeReadWork(session: CxSession, task: StudyTaskEntity): AppResult<CxWorkReadResult> {
        val params = buildJsonObject {
            put("session", json.encodeToJsonElement(session))
            put("task", json.encodeToJsonElement(task.toCxTaskRef()))
        }
        return nativeGateway.invokeChaoxing<CxWorkReadResult>("work.read", params)
    }

    private suspend fun solveAllQuestions(
        task: StudyTaskEntity,
        fingerprint: String,
        questions: List<CxWorkQuestion>,
        tikuGate: DynamicConcurrencyGate,
    ): List<StudyWorkDraftEntity> {
        val results = ArrayList<StudyWorkDraftEntity>(questions.size)
        for ((index, question) in questions.withIndex()) {
            val draft = tikuGate.withPermit {
                solveSingleQuestion(task, fingerprint, question, index)
            }
            results.add(draft)
        }
        return results
    }

    private suspend fun solveSingleQuestion(
        task: StudyTaskEntity,
        fingerprint: String,
        question: CxWorkQuestion,
        sortOrder: Int,
    ): StudyWorkDraftEntity {
        val nowMs = timeProvider.currentTimeMillis()
        val questionJson = json.encodeToString(question)
        val solveRes = tikuRepository.solveQuestion(
            question = question.toTikuInput(),
            cacheScopeKey = task.accountId,
            forceRefresh = false,
        )
        return when (solveRes) {
            is AppResult.Failure -> StudyWorkDraftEntity(
                draftId = UUID.randomUUID().toString(),
                taskId = task.taskId,
                sheetFingerprint = fingerprint,
                questionId = question.id,
                questionType = question.type,
                questionTitle = question.title,
                questionJson = questionJson,
                rawAnswer = "",
                mappedValuesJson = encodeValues(emptyList()),
                answerSource = SOURCE_ERROR,
                errorDetail = solveRes.error.message,
                sortOrder = sortOrder,
                updatedAtMs = nowMs,
            )

            is AppResult.Success -> {
                val outcome = solveRes.data
                val mappedRes = mapAnswerDeterministic(question, outcome.answer)
                val mappedValues = (mappedRes as? AppResult.Success)?.data?.values.orEmpty()
                val errDetail = (mappedRes as? AppResult.Failure)?.let {
                    StudyNativeErrorCodec.decode(it.error.message).detail
                }.orEmpty()
                StudyWorkDraftEntity(
                    draftId = UUID.randomUUID().toString(),
                    taskId = task.taskId,
                    sheetFingerprint = fingerprint,
                    questionId = question.id,
                    questionType = question.type,
                    questionTitle = question.title,
                    questionJson = questionJson,
                    rawAnswer = outcome.answer,
                    mappedValuesJson = encodeValues(mappedValues),
                    answerSource = if (outcome.fromCache) SOURCE_CACHE else SOURCE_LLM,
                    cacheEntryId = outcome.cacheEntryId,
                    totalTokens = outcome.totalTokens,
                    usageComplete = outcome.usageComplete,
                    errorDetail = errDetail,
                    sortOrder = sortOrder,
                    updatedAtMs = nowMs,
                )
            }
        }
    }

    private suspend fun mapAnswerDeterministic(question: CxWorkQuestion, rawAnswer: String): AppResult<CxWorkAnswer> {
        val params = buildJsonObject {
            put("question", json.encodeToJsonElement(question))
            put("raw", rawAnswer)
        }
        return nativeGateway.invokeChaoxing<CxWorkAnswer>("work.map_answer", params)
    }

    private suspend fun commitWorkDrafts(
        task: StudyTaskEntity,
        fingerprint: String,
        drafts: List<StudyWorkDraftEntity>,
        onVerifyAfterSubmit: suspend (StudyTaskEntity) -> AppResult<Boolean>,
    ): AppResult<String> {
        val prepRes = prepareWorkSubmitPlan(task, fingerprint, drafts)
        if (prepRes is AppResult.Failure) return prepRes
        val (originLease, planElem, parsedPlan) = (prepRes as AppResult.Success).data
        sessionAssembler.recordUpdatedSession(
            task.accountId,
            parsedPlan.updatedSession,
            originGeneration = originLease.generation,
        )
        if (parsedPlan.alreadySubmitted) {
            return verifyPostSubmission(task, onVerifyAfterSubmit, drafts.size)
        }
        val commitSession = parsedPlan.updatedSession ?: originLease.session
        val commitParams = buildJsonObject {
            put("session", json.encodeToJsonElement(commitSession))
            put("plan", planElem)
        }
        val commitRes = nativeGateway.invokeChaoxing<CxWorkSubmitResult>("work.commit_submit", commitParams)
        return when (commitRes) {
            is AppResult.Success -> {
                sessionAssembler.recordUpdatedSession(
                    task.accountId,
                    commitRes.data.updatedSession,
                    originGeneration = originLease.generation,
                )
                verifyPostSubmission(task, onVerifyAfterSubmit, drafts.size)
            }

            is AppResult.Failure -> {
                val err = StudyNativeErrorCodec.decode(commitRes.error.message)
                if (err.failureClass == "submission_unknown") {
                    markSubmissionUnknown(task, drafts.size, err.failureClass, err.detail)
                    AppResult.Success(StudyTaskStatus.SUBMISSION_UNKNOWN)
                } else {
                    commitRes
                }
            }
        }
    }

    private suspend fun prepareWorkSubmitPlan(
        task: StudyTaskEntity,
        fingerprint: String,
        drafts: List<StudyWorkDraftEntity>,
    ): AppResult<Triple<StudySessionLease, JsonElement, CxWorkPrepareSubmitResult>> {
        val leaseRes = sessionAssembler.acquireSessionLease(task.accountId)
        if (leaseRes is AppResult.Failure) return leaseRes
        val lease = (leaseRes as AppResult.Success).data
        val answers = drafts.map { draft ->
            CxWorkAnswer(questionId = draft.questionId, values = decodeValues(draft.mappedValuesJson))
        }
        val prepareParams = buildJsonObject {
            put("session", json.encodeToJsonElement(lease.session))
            put("task", json.encodeToJsonElement(task.toCxTaskRef()))
            put("fingerprint", fingerprint)
            put("answers", json.encodeToJsonElement(answers))
        }
        val planRes = nativeGateway.invokeChaoxingRaw("work.prepare_submit", prepareParams)
        if (planRes is AppResult.Failure) return planRes
        val planElem = (planRes as AppResult.Success).data
        val parsedPlan = runCatching {
            json.decodeFromJsonElement<CxWorkPrepareSubmitResult>(planElem)
        }.getOrElse { err ->
            return AppResult.Failure(DomainError.Unknown("提交表单解析失败：${err.message}", cause = err))
        }
        return AppResult.Success(Triple(lease, planElem, parsedPlan))
    }

    private suspend fun verifyPostSubmission(
        task: StudyTaskEntity,
        onVerifyAfterSubmit: suspend (StudyTaskEntity) -> AppResult<Boolean>,
        totalCount: Int,
    ): AppResult<String> = when (val verifyRes = onVerifyAfterSubmit(task)) {
        is AppResult.Success -> {
            if (verifyRes.data) {
                AppResult.Success(StudyTaskStatus.COMPLETED)
            } else {
                markSubmissionUnknown(
                    task = task,
                    totalCount = totalCount,
                    failureClass = "unconfirmed",
                    detail = "试卷已提交但平台尚未确认通过，请稍后点击核验状态确认",
                )
                AppResult.Success(StudyTaskStatus.SUBMISSION_UNKNOWN)
            }
        }

        is AppResult.Failure -> {
            val detail = StudyNativeErrorCodec.decode(verifyRes.error.message).detail
            markSubmissionUnknown(
                task = task,
                totalCount = totalCount,
                failureClass = "verify_after_submit_failed",
                detail = "试卷已提交但核验失败（$detail），请点击核验状态确认",
            )
            AppResult.Success(StudyTaskStatus.SUBMISSION_UNKNOWN)
        }
    }

    private suspend fun markSubmissionUnknown(
        task: StudyTaskEntity,
        totalCount: Int,
        failureClass: String,
        detail: String,
    ) {
        taskDao.updateExecutionState(
            taskId = task.taskId,
            status = StudyTaskStatus.SUBMISSION_UNKNOWN,
            playedSec = totalCount,
            mediaPlanJson = null,
            failureClass = failureClass,
            failureDetail = detail,
            updatedAtMs = timeProvider.currentTimeMillis(),
        )
    }

    private fun CxWorkQuestion.toTikuInput(): TikuQuestionInput {
        val optionsText = options.joinToString("\n") { opt ->
            val label = opt.label.trim()
            if (label.isNotEmpty()) "$label. ${opt.text}" else opt.text
        }
        val imageUrls = images.mapNotNull { img ->
            if (img.base64.isBlank()) null else "data:${img.mimeType.ifBlank { "image/png" }};base64,${img.base64}"
        }
        val audioUrls = audios.mapNotNull { aud ->
            if (aud.base64.isBlank()) null else "data:${aud.mimeType.ifBlank { "audio/mpeg" }};base64,${aud.base64}"
        }
        return TikuQuestionInput(
            title = title,
            options = optionsText,
            type = type,
            images = imageUrls,
            audios = audioUrls,
        )
    }

    private fun StudyTaskEntity.toCxTaskRef(): CxTaskRef = CxTaskRef(
        cardIndex = cardIndex,
        course = CxCourseRef(courseId = courseId, classId = clazzId, cpi = cpi),
        chapterId = chapterId,
        objectId = objectId,
        taskPointId = jobId,
    )

    private fun encodeValues(values: List<String>): String = json.encodeToString(values)

    private fun decodeValues(raw: String): List<String> =
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())

    companion object {
        const val SOURCE_CACHE = "CACHE"
        const val SOURCE_LLM = "LLM"
        const val SOURCE_MANUAL = "MANUAL"
        const val SOURCE_ERROR = "ERROR"
    }
}
