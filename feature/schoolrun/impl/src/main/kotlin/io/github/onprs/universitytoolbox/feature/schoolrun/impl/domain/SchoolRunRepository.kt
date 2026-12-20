package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.CheckpointAssignResponseDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunProtocolConstants
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.UploadSunshineRunPayloadDto
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToLong
import kotlin.random.Random
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

/**
 * 模拟校园跑核心业务仓储：
 * - 服务端为唯一事实来源：统计、规则、打卡点、全部记录及详情均实时向服务端拉取；
 * - 模拟上报后即时回读核验，并将批次登记委托给按账号物理隔离的 [SchoolRunLedgerRepository]。
 */
@Singleton
class SchoolRunRepository @Inject constructor(
    private val accountRepository: SchoolRunAccountRepository,
    private val ledgerRepository: SchoolRunLedgerRepository,
    private val apiClient: SchoolRunApiClient,
    private val timeProvider: TimeProvider,
) {
    private data class UploadDayContext(
        val account: SchoolRunAccountEntity,
        val token: String,
        val zoneId: ZoneId,
        val plan: SimulationUploadPlan,
        val checkpoints: List<LatLngPointDto>,
        val baseDistance: Double,
        val paceRange: Pair<Double, Double>,
        val windowRange: Pair<Int, Int>,
        val random: Random,
    )

    fun observeLedgerBatches(accountId: String): Flow<List<LedgerBatchItem>> =
        ledgerRepository.observeLedgerBatches(accountId)

    suspend fun fetchDashboard(
        accountId: String,
        excludeGroupTags: List<String> = emptyList(),
    ): AppResult<SchoolRunDashboardSnapshot> = accountRepository.withValidSession(accountId) { account, token ->
        val stats = when (val res = apiClient.getMyStats(account.peBaseUrl, token)) {
            is AppResult.Failure -> return@withValidSession res
            is AppResult.Success -> res.data
        }
        val settings = when (val res = apiClient.getMySettings(account.peBaseUrl, token)) {
            is AppResult.Failure -> return@withValidSession res
            is AppResult.Success -> res.data
        }
        val checkpoints = when (
            val res = apiClient.assignCheckpoints(account.peBaseUrl, token, excludeGroupTags = excludeGroupTags)
        ) {
            is AppResult.Failure -> return@withValidSession res
            is AppResult.Success -> res.data
        }
        val campusZone = checkpoints.schoolZone.ifEmpty {
            (apiClient.getMyCampusZone(account.peBaseUrl, token) as? AppResult.Success)?.data.orEmpty()
        }
        AppResult.Success(
            SchoolRunDashboardSnapshot(
                stats = stats,
                rules = SchoolRunRuleResolver.resolveRules(settings),
                assignedCheckpoints = checkpoints,
                campusZone = campusZone,
            ),
        )
    }

    suspend fun refreshCheckpoints(
        accountId: String,
        excludeGroupTags: List<String> = emptyList(),
    ): AppResult<CheckpointAssignResponseDto> = accountRepository.withValidSession(accountId) { account, token ->
        apiClient.assignCheckpoints(account.peBaseUrl, token, excludeGroupTags = excludeGroupTags)
    }

    suspend fun fetchAllServerRecords(accountId: String): AppResult<ServerRecordsSnapshot> =
        accountRepository.withValidSession(accountId) { account, token ->
            val stats = when (val res = apiClient.getMyStats(account.peBaseUrl, token)) {
                is AppResult.Failure -> return@withValidSession res
                is AppResult.Success -> res.data
            }
            val rows = when (
                val res = apiClient.getMyRecords(
                    peBaseUrl = account.peBaseUrl,
                    campusToken = token,
                    page = 0,
                    size = SchoolRunProtocolConstants.DEFAULT_RECORDS_PAGE_SIZE,
                )
            ) {
                is AppResult.Failure -> return@withValidSession res
                is AppResult.Success -> res.data.sortedByDescending { it.startTime }
            }
            AppResult.Success(
                ServerRecordsSnapshot(
                    stats = stats,
                    records = rows,
                    countMismatchWarning = stats.totalRuns > 0 && stats.totalRuns != rows.size,
                ),
            )
        }

    suspend fun fetchRecordDetail(accountId: String, recordId: String): AppResult<SunshineRunRecordDto?> =
        accountRepository.withValidSession(accountId) { account, token ->
            apiClient.getRecord(account.peBaseUrl, token, recordId)
        }

    fun generatePreviewTrack(
        checkpoints: List<LatLngPointDto>,
        rules: ResolvedRunRules,
        plan: SimulationUploadPlan,
        requiredDistanceMeters: Double? = null,
    ): SimulatedTrack {
        val random = plan.seed?.let { Random(it) } ?: Random(timeProvider.currentTimeMillis())
        val paceRange = SchoolRunRuleResolver.resolveSafePaceRange(
            rules = rules,
            centerPace = plan.centerPaceMinPerKm,
            paceBand = plan.paceBand,
            overrideRange = plan.customPaceRange,
        )
        val baseDistance = plan.customDistanceMeters ?: requiredDistanceMeters ?: rules.distanceMeters
        val (distTarget, durationSeconds) = sampleDistanceAndDuration(plan, baseDistance, paceRange, random)
        return TrackSimulator.buildTrack(
            checkpoints = checkpoints,
            targetMeters = distTarget,
            durationSeconds = durationSeconds,
            random = random,
            noiseMeters = plan.jitterMeters,
            randomizeCalories = plan.randomize,
        )
    }

    suspend fun executeUploadPlan(
        accountId: String,
        plan: SimulationUploadPlan,
        rules: ResolvedRunRules,
        assignedCheckpoints: CheckpointAssignResponseDto,
        zoneId: ZoneId = ZoneId.systemDefault(),
        onProgress: (UploadProgressSnapshot) -> Unit = {},
    ): AppResult<BatchUploadReport> {
        val checkpoints = assignedCheckpoints.checkpoints.map { LatLngPointDto(it.latitude, it.longitude) }
        if (checkpoints.isEmpty()) {
            return AppResult.Failure(DomainError.Validation("当前未获取到有效打卡点，请先刷新打卡点"))
        }
        val effectiveDays = if (plan.direction == SimulationDirection.TODAY) {
            1
        } else {
            plan.days.coerceIn(1, SimulationUploadPlan.MAX_BATCH_DAYS)
        }
        return accountRepository.withValidSession(accountId) { account, token ->
            val ctx = UploadDayContext(
                account = account,
                token = token,
                zoneId = zoneId,
                plan = plan,
                checkpoints = checkpoints,
                baseDistance = plan.customDistanceMeters
                    ?: assignedCheckpoints.requiredDistanceMeters
                    ?: rules.distanceMeters,
                paceRange = SchoolRunRuleResolver.resolveSafePaceRange(
                    rules = rules,
                    centerPace = plan.centerPaceMinPerKm,
                    paceBand = plan.paceBand,
                    overrideRange = plan.customPaceRange,
                ),
                windowRange = resolveEffectiveWindow(rules, plan),
                random = plan.seed?.let { Random(it) } ?: Random(timeProvider.currentTimeMillis()),
            )
            runUploadLoop(ctx, effectiveDays, onProgress)
        }
    }

    fun pickRecordsForDeletion(
        records: List<SunshineRunRecordDto>,
        filter: RecordDeleteFilter,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<SunshineRunRecordDto> {
        val today = Instant.ofEpochMilli(timeProvider.currentTimeMillis()).atZone(zoneId).toLocalDate()
        val filtered = records.filter { rec ->
            val recDay = Instant.ofEpochMilli(rec.startTime).atZone(zoneId).toLocalDate()
            val matchScope = when (filter.scope) {
                RecordDeleteScope.PAST -> recDay.isBefore(today)
                RecordDeleteScope.FUTURE -> recDay.isAfter(today)
                RecordDeleteScope.ALL -> true
            }
            val matchFrom = filter.fromDate == null || !recDay.isBefore(filter.fromDate)
            val matchTo = filter.toDate == null || !recDay.isAfter(filter.toDate)
            matchScope && matchFrom && matchTo
        }
        val sorted = when (filter.order) {
            RecordSortOrder.NEWEST -> filtered.sortedByDescending { it.startTime }
            RecordSortOrder.OLDEST -> filtered.sortedBy { it.startTime }
        }
        return sorted.take(filter.count.coerceAtLeast(0))
    }

    suspend fun deleteRecordsSafely(accountId: String, recordIds: List<String>): AppResult<DeleteExecutionSummary> =
        ledgerRepository.deleteRecordsSafely(accountId, recordIds)

    suspend fun rollbackBatches(
        accountId: String,
        batchId: String? = null,
        rollbackAll: Boolean = false,
    ): AppResult<DeleteExecutionSummary> = ledgerRepository.rollbackBatches(accountId, batchId, rollbackAll)

    suspend fun auditLedger(accountId: String, zoneId: ZoneId = ZoneId.systemDefault()): AppResult<LedgerAuditReport> =
        ledgerRepository.auditLedger(accountId, zoneId)

    suspend fun pruneLedger(
        accountId: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): AppResult<LedgerPruneSummary> = ledgerRepository.pruneLedger(accountId, zoneId)

    suspend fun adoptFromServer(accountId: String, applyToLedger: Boolean = true): AppResult<AdoptFingerprintResult> =
        ledgerRepository.adoptFromServer(accountId, applyToLedger)

    suspend fun forgetLedger(accountId: String) = ledgerRepository.forgetLedger(accountId)

    private suspend fun runUploadLoop(
        ctx: UploadDayContext,
        effectiveDays: Int,
        onProgress: (UploadProgressSnapshot) -> Unit,
    ): AppResult<BatchUploadReport> = coroutineScope {
        val statsBefore = (apiClient.getMyStats(ctx.account.peBaseUrl, ctx.token) as? AppResult.Success)?.data
        val today = Instant.ofEpochMilli(timeProvider.currentTimeMillis()).atZone(ctx.zoneId).toLocalDate()
        val validIds = mutableListOf<String>()
        val invalidIds = mutableListOf<String>()
        val allIds = mutableListOf<String>()
        val dayResults = mutableListOf<UploadDayResult>()
        var cancelled = false

        try {
            for (index in 0 until effectiveDays) {
                ensureActive()
                val targetDate = computeTargetDate(today, ctx.plan.direction, ctx.plan.startOffsetDays, index)
                val dayResult = uploadSingleDay(ctx, index, targetDate)
                dayResults.add(dayResult)
                if (!dayResult.recordId.isNullOrBlank()) {
                    allIds.add(dayResult.recordId)
                    if (dayResult.valid) validIds.add(dayResult.recordId) else invalidIds.add(dayResult.recordId)
                }
                onProgress(UploadProgressSnapshot(index + 1, effectiveDays, dayResult))
            }
        } catch (_: CancellationException) {
            cancelled = true
        }

        val statsAfter = (apiClient.getMyStats(ctx.account.peBaseUrl, ctx.token) as? AppResult.Success)?.data
        val savedBatchId = if (allIds.isNotEmpty()) {
            ledgerRepository.recordUploadBatch(
                accountId = ctx.account.id,
                direction = ctx.plan.direction,
                requestedDays = effectiveDays,
                allIds = allIds,
                validCount = validIds.size,
                invalidCount = invalidIds.size,
                statsBefore = statsBefore,
                statsAfter = statsAfter,
            )
        } else {
            null
        }
        AppResult.Success(
            BatchUploadReport(
                batchId = savedBatchId,
                direction = ctx.plan.direction,
                requestedDays = effectiveDays,
                validIds = validIds,
                invalidIds = invalidIds,
                allUploadedIds = allIds,
                results = dayResults,
                statsBefore = statsBefore,
                statsAfter = statsAfter,
                cancelled = cancelled,
            ),
        )
    }

    private suspend fun uploadSingleDay(ctx: UploadDayContext, dayIndex: Int, targetDate: LocalDate): UploadDayResult {
        val (distTarget, durationSeconds) = sampleDistanceAndDuration(
            plan = ctx.plan,
            baseDistance = ctx.baseDistance,
            paceRange = ctx.paceRange,
            random = ctx.random,
        )
        val startMs = computeStartEpochMillis(ctx, targetDate, durationSeconds)
        val durationMs = (durationSeconds * MILLIS_PER_SECOND).roundToLong()
        val track = TrackSimulator.buildTrack(
            checkpoints = ctx.checkpoints,
            targetMeters = distTarget,
            durationSeconds = durationSeconds,
            random = ctx.random,
            noiseMeters = ctx.plan.jitterMeters,
            randomizeCalories = ctx.plan.randomize,
        )
        val payload = buildUploadPayload(ctx, track, startMs, durationMs)
        return sendAndVerifyPayload(ctx, dayIndex, payload, durationSeconds)
    }

    private fun buildUploadPayload(
        ctx: UploadDayContext,
        track: SimulatedTrack,
        startMs: Long,
        durationMs: Long,
    ): UploadSunshineRunPayloadDto {
        val checkedCount = (ctx.plan.checkPointsCountOverride ?: ctx.checkpoints.size)
            .coerceIn(0, ctx.checkpoints.size)
        return UploadSunshineRunPayloadDto(
            startTime = startMs,
            endTime = startMs + durationMs,
            totalDistance = track.totalDistanceMeters,
            totalDuration = durationMs,
            avgPace = track.avgPaceMinPerKm,
            calories = track.estimatedCalories,
            checkPointsCount = checkedCount,
            totalCheckPoints = ctx.checkpoints.size,
            pathPoints = track.points,
            valid = true,
            invalidReason = null,
            runMode = SchoolRunProtocolConstants.RUN_MODE_ON_CAMPUS,
            halfDistanceFaceRequired = false,
            halfDistanceFaceVerified = false,
        )
    }

    private suspend fun sendAndVerifyPayload(
        ctx: UploadDayContext,
        dayIndex: Int,
        payload: UploadSunshineRunPayloadDto,
        durationSeconds: Double,
    ): UploadDayResult {
        val uploadRes = apiClient.uploadRun(ctx.account.peBaseUrl, ctx.token, payload)
        if (uploadRes is AppResult.Failure) {
            return failedDayResult(dayIndex, payload, durationSeconds, uploadRes.error.message)
        }
        val uploaded = (uploadRes as AppResult.Success).data
        val recordId = uploaded.record?.id?.takeIf { it.isNotBlank() }
            ?: return failedDayResult(dayIndex, payload, durationSeconds, uploaded.message.ifBlank { "服务端未返回记录 ID" })

        val stored = (apiClient.getRecord(ctx.account.peBaseUrl, ctx.token, recordId) as? AppResult.Success)?.data
        val drift = SchoolRunRuleResolver.compareSentAndStored(payload, stored)
        val effectiveValid = stored?.valid ?: false
        val effectiveReason = stored?.invalidReason ?: uploaded.message.takeIf { !effectiveValid && it.isNotBlank() }
        return UploadDayResult(
            dayIndex = dayIndex,
            startTimeEpochMs = payload.startTime,
            recordId = recordId,
            uploadedDistanceMeters = payload.totalDistance,
            uploadedDurationSeconds = durationSeconds,
            uploadedPaceMinPerKm = payload.avgPace,
            serverCreatedAtEpochMs = stored?.createdAt,
            valid = effectiveValid,
            invalidReason = effectiveReason,
            errorMessage = null,
            drift = drift,
        )
    }

    private fun failedDayResult(
        dayIndex: Int,
        payload: UploadSunshineRunPayloadDto,
        durationSeconds: Double,
        errorMessage: String,
    ): UploadDayResult = UploadDayResult(
        dayIndex = dayIndex,
        startTimeEpochMs = payload.startTime,
        recordId = null,
        uploadedDistanceMeters = payload.totalDistance,
        uploadedDurationSeconds = durationSeconds,
        uploadedPaceMinPerKm = payload.avgPace,
        serverCreatedAtEpochMs = null,
        valid = false,
        invalidReason = null,
        errorMessage = errorMessage,
    )

    private fun sampleDistanceAndDuration(
        plan: SimulationUploadPlan,
        baseDistance: Double,
        paceRange: Pair<Double, Double>,
        random: Random,
    ): Pair<Double, Double> {
        val (paceMin, paceMax) = paceRange
        val paceTarget = if (plan.randomize) {
            paceMin + random.nextDouble() * (paceMax - paceMin)
        } else {
            plan.centerPaceMinPerKm.coerceIn(paceMin, paceMax)
        }
        val distTarget = if (plan.randomize && plan.customDistanceMeters == null) {
            baseDistance * (RANDOM_DIST_MIN_RATIO + random.nextDouble() * RANDOM_DIST_SPAN_RATIO)
        } else {
            baseDistance + if (plan.customDistanceMeters == null) {
                SimulationUploadPlan.DEFAULT_EXTRA_DISTANCE_METERS
            } else {
                0.0
            }
        }
        val durationSeconds = (distTarget / METERS_PER_KM) * paceTarget * SECONDS_PER_MINUTE
        return distTarget to durationSeconds
    }

    private fun resolveEffectiveWindow(rules: ResolvedRunRules, plan: SimulationUploadPlan): Pair<Int, Int> {
        val custom = plan.customTimeWindowMinutes
        return if (custom != null) {
            SchoolRunRuleResolver.resolveStartWindow(custom.first, custom.second)
        } else {
            rules.effectiveWindowStartMinute to rules.effectiveWindowEndMinute
        }
    }

    private fun computeTargetDate(
        today: LocalDate,
        direction: SimulationDirection,
        offsetDays: Int,
        index: Int,
    ): LocalDate {
        val safeOffset = offsetDays.coerceAtLeast(0).toLong()
        return when (direction) {
            SimulationDirection.TODAY -> today
            SimulationDirection.FUTURE -> today.plusDays(safeOffset + index + 1L)
            SimulationDirection.PAST -> today.minusDays(safeOffset + index + 1L)
        }
    }

    private fun computeStartEpochMillis(ctx: UploadDayContext, targetDate: LocalDate, durationSeconds: Double): Long {
        if (ctx.plan.direction == SimulationDirection.TODAY && !ctx.plan.randomize) {
            val endMs = timeProvider.currentTimeMillis() - TODAY_END_BUFFER_MILLIS
            return endMs - (durationSeconds * MILLIS_PER_SECOND).roundToLong()
        }
        val (winLo, winHi) = ctx.windowRange
        val minuteOfDay = if (ctx.plan.randomize) {
            if (winHi > winLo) ctx.random.nextInt(winLo, winHi) else winLo
        } else {
            ctx.plan.fixedStartMinuteOfDay.coerceIn(0, SchoolRunRuleResolver.MINUTES_PER_DAY - 1)
        }
        val secondOffset = if (ctx.plan.randomize) ctx.random.nextInt(0, SECONDS_PER_MINUTE_INT) else 0
        return targetDate.atStartOfDay(ctx.zoneId)
            .plusMinutes(minuteOfDay.toLong())
            .plusSeconds(secondOffset.toLong())
            .toInstant()
            .toEpochMilli()
    }

    companion object {
        const val LEDGER_SOURCE_UPLOAD = "upload"
        const val LEDGER_SOURCE_FINGERPRINT = "server-fingerprint"
        const val LEDGER_DIRECTION_ADOPTED = "adopted"

        private const val RANDOM_DIST_MIN_RATIO = 1.01
        private const val RANDOM_DIST_SPAN_RATIO = 0.04
        private const val METERS_PER_KM = 1000.0
        private const val SECONDS_PER_MINUTE = 60.0
        private const val SECONDS_PER_MINUTE_INT = 60
        private const val MILLIS_PER_SECOND = 1000.0
        private const val TODAY_END_BUFFER_MILLIS = 5 * 60 * 1000L
    }
}
