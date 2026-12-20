package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.security.Redactor
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.database.ToolboxMetadataRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudySnapshotDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskDao
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * 聚合刷课核心 DAO 句柄、运行期偏好、脱敏日志落库与宿主诊断审计上报，避免调度器构造函数膨胀。
 */
@Singleton
class StudyPlanStorage {
    val planDao: StudyPlanDao
    val snapshotDao: StudySnapshotDao
    val taskDao: StudyTaskDao
    val runLogDao: StudyRunLogDao
    val preferencesRepository: StudyPreferencesRepository
    val timeProvider: TimeProvider
    private val metadataRepository: ToolboxMetadataRepository?

    @Inject
    constructor(
        planDao: StudyPlanDao,
        snapshotDao: StudySnapshotDao,
        taskDao: StudyTaskDao,
        runLogDao: StudyRunLogDao,
        preferencesRepository: StudyPreferencesRepository,
        timeProvider: TimeProvider,
        metadataRepository: ToolboxMetadataRepository,
    ) {
        this.planDao = planDao
        this.snapshotDao = snapshotDao
        this.taskDao = taskDao
        this.runLogDao = runLogDao
        this.preferencesRepository = preferencesRepository
        this.timeProvider = timeProvider
        this.metadataRepository = metadataRepository
    }

    internal constructor(
        planDao: StudyPlanDao,
        snapshotDao: StudySnapshotDao,
        taskDao: StudyTaskDao,
        runLogDao: StudyRunLogDao,
        preferencesRepository: StudyPreferencesRepository,
        timeProvider: TimeProvider,
    ) {
        this.planDao = planDao
        this.snapshotDao = snapshotDao
        this.taskDao = taskDao
        this.runLogDao = runLogDao
        this.preferencesRepository = preferencesRepository
        this.timeProvider = timeProvider
        this.metadataRepository = null
    }

    suspend fun appendLog(planId: String, taskId: String, level: String, category: String, message: String) {
        runLogDao.insert(
            StudyRunLogEntity(
                planId = planId,
                taskId = taskId,
                level = level,
                category = category,
                message = Redactor.redactText(message),
                timestampMs = timeProvider.currentTimeMillis(),
            ),
        )
        runLogDao.trimToLatest()
    }

    suspend fun recordDiagnosticEvent(action: String, status: String, summary: String) {
        val repo = metadataRepository ?: return
        runCatching {
            repo.logAuditEvent(
                category = AUDIT_CATEGORY,
                action = action,
                status = status,
                summary = summary,
                toolId = CHAOXING_STUDY_TOOL_ID,
            )
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private companion object {
        const val AUDIT_CATEGORY = "CHAOXING_STUDY"
    }
}
