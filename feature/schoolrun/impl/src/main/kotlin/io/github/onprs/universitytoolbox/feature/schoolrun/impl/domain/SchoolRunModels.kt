package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.CheckpointAssignResponseDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunStatsDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import java.time.LocalDate

/**
 * 模拟记录日期排布方向。
 */
enum class SimulationDirection(val code: String) {
    /** 仅今日单次。 */
    TODAY("today"),

    /** 从明天起向未来逐日生成（可叠加起始偏移天数）。 */
    FUTURE("future"),

    /** 从昨天起向过去逐日补录（可叠加起始偏移天数）。 */
    PAST("past"),
    ;

    companion object {
        fun fromCode(raw: String): SimulationDirection =
            entries.firstOrNull { it.code.equals(raw, ignoreCase = true) } ?: FUTURE
    }
}

/**
 * 模拟上传任务配置。
 */
data class SimulationUploadPlan(
    val days: Int = 1,
    val direction: SimulationDirection = SimulationDirection.TODAY,
    val startOffsetDays: Int = 0,
    val centerPaceMinPerKm: Double = DEFAULT_CENTER_PACE,
    val fixedStartMinuteOfDay: Int = DEFAULT_FIXED_START_MINUTE,
    val customDistanceMeters: Double? = null,
    val randomize: Boolean = true,
    val paceBand: Double = DEFAULT_PACE_BAND,
    val customPaceRange: Pair<Double, Double>? = null,
    val customTimeWindowMinutes: Pair<Int, Int>? = null,
    val jitterMeters: Double = DEFAULT_JITTER_METERS,
    val seed: Long? = null,
    val checkPointsCountOverride: Int? = null,
) {
    companion object {
        const val DEFAULT_CENTER_PACE = 5.6
        const val DEFAULT_PACE_BAND = 0.6
        const val DEFAULT_JITTER_METERS = 2.0
        const val DEFAULT_FIXED_START_MINUTE = 450 // 07:30
        const val MAX_BATCH_DAYS = 60
        const val DEFAULT_EXTRA_DISTANCE_METERS = 60.0
    }
}

/**
 * 单日上传与回读核验结果。
 */
data class UploadDayResult(
    val dayIndex: Int,
    val startTimeEpochMs: Long,
    val recordId: String?,
    val uploadedDistanceMeters: Double,
    val uploadedDurationSeconds: Double,
    val uploadedPaceMinPerKm: Double,
    val serverCreatedAtEpochMs: Long?,
    val valid: Boolean,
    val invalidReason: String?,
    val errorMessage: String?,
    val drift: UploadVerificationDrift = UploadVerificationDrift(),
)

/**
 * 上传进度快照。
 */
data class UploadProgressSnapshot(val completed: Int, val total: Int, val latestResult: UploadDayResult?)

/**
 * 批量上传汇总报告。
 */
data class BatchUploadReport(
    val batchId: String?,
    val direction: SimulationDirection,
    val requestedDays: Int,
    val validIds: List<String>,
    val invalidIds: List<String>,
    val allUploadedIds: List<String>,
    val results: List<UploadDayResult>,
    val statsBefore: SchoolRunStatsDto?,
    val statsAfter: SchoolRunStatsDto?,
    val cancelled: Boolean = false,
)

/**
 * 服务端仪表盘实时快照（全部来自服务端，不在本地缓存记录）。
 */
data class SchoolRunDashboardSnapshot(
    val stats: SchoolRunStatsDto,
    val rules: ResolvedRunRules,
    val assignedCheckpoints: CheckpointAssignResponseDto,
    val campusZone: List<LatLngPointDto>,
)

/**
 * 按条件删除记录的范围筛选。
 */
enum class RecordDeleteScope {
    PAST,
    FUTURE,
    ALL,
}

/**
 * 按条件删除记录的排序方向。
 */
enum class RecordSortOrder {
    NEWEST,
    OLDEST,
}

/**
 * 按条件筛选待删记录参数。
 */
data class RecordDeleteFilter(
    val scope: RecordDeleteScope = RecordDeleteScope.PAST,
    val count: Int = 5,
    val order: RecordSortOrder = RecordSortOrder.NEWEST,
    val fromDate: LocalDate? = null,
    val toDate: LocalDate? = null,
)

/**
 * 删除或回滚执行汇总。
 */
data class DeleteExecutionSummary(
    val deletedCount: Int,
    val alreadyGoneCount: Int,
    val skippedForeignCount: Int,
    val failedCount: Int,
    val validRunsBefore: Int?,
    val validRunsAfter: Int?,
    val totalRunsBefore: Int?,
    val totalRunsAfter: Int?,
)

/**
 * 本地账本批次展示模型。
 */
data class LedgerBatchItem(
    val batchId: String,
    val accountId: String,
    val direction: String,
    val requestedDays: Int,
    val recordIds: List<String>,
    val validCount: Int,
    val invalidCount: Int,
    val validRunsBefore: Int?,
    val validRunsAfter: Int?,
    val source: String,
    val createdAtEpochMs: Long,
)

/**
 * 服务端记录与本地账号账本对账报告。
 */
data class LedgerAuditReport(
    val serverTotalRuns: Int,
    val serverValidRuns: Int,
    val serverListedCount: Int,
    val serverListedValidCount: Int,
    val coveredDatesCount: Int,
    val duplicateDatesCount: Int,
    val ledgerTotalEntries: Int,
    val ledgerUniqueEntries: Int,
    val orphanIds: List<String>,
    val unregisteredServerIds: List<String>,
    val serverRecordsTruncatedWarning: Boolean,
)

/**
 * 清理账本结果。
 */
data class LedgerPruneSummary(val removedEntriesCount: Int, val auditAfter: LedgerAuditReport)

/**
 * 从服务端反推指纹批次的结果。
 */
data class AdoptFingerprintResult(val group: FingerprintGroup?, val registeredBatchId: String?)

/**
 * 完整服务端记录查询结果（携带列表总数校验告警标志）。
 */
data class ServerRecordsSnapshot(
    val stats: SchoolRunStatsDto,
    val records: List<SunshineRunRecordDto>,
    val countMismatchWarning: Boolean,
)
