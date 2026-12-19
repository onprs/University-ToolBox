package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.security.Redactor
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudySnapshotDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskDao
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聚合刷课核心 DAO 句柄、运行期偏好与脱敏日志落库，避免调度器构造函数膨胀。
 */
@Singleton
class StudyPlanStorage @Inject constructor(
    val planDao: StudyPlanDao,
    val snapshotDao: StudySnapshotDao,
    val taskDao: StudyTaskDao,
    val runLogDao: StudyRunLogDao,
    val preferencesRepository: StudyPreferencesRepository,
    val timeProvider: TimeProvider,
) {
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
}
