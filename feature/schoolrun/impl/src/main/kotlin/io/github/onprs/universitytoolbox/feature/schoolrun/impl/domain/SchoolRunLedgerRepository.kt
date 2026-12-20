package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunLedgerBatchEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunLedgerDao
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunProtocolConstants
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunStatsDto
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

internal data class VerifiedDeletionOutcome(
    val deletedIds: Set<String>,
    val goneCount: Int,
    val skippedForeignCount: Int,
    val skippedForeignIds: Set<String>,
    val failedCount: Int,
    val failedIds: Set<String>,
)

/**
 * 模拟校园跑按账号物理隔离的本地操作账本与安全回滚仓储。
 * - 只存储本工具上传或指纹反推的记录 ID，不缓存服务端列表；
 * - 删除或回滚前逐条向服务端核对 `studentId == 当前账号学号`，杜绝越权删除。
 */
@Singleton
class SchoolRunLedgerRepository @Inject constructor(
    private val accountRepository: SchoolRunAccountRepository,
    private val apiClient: SchoolRunApiClient,
    private val ledgerDao: SchoolRunLedgerDao,
    private val timeProvider: TimeProvider,
    private val json: Json,
) {
    fun observeLedgerBatches(accountId: String): Flow<List<LedgerBatchItem>> =
        ledgerDao.observeByAccount(accountId).map { list -> list.map(::toLedgerBatchItem) }

    @Suppress("LongParameterList")
    suspend fun recordUploadBatch(
        accountId: String,
        direction: SimulationDirection,
        requestedDays: Int,
        allIds: List<String>,
        validCount: Int,
        invalidCount: Int,
        statsBefore: SchoolRunStatsDto?,
        statsAfter: SchoolRunStatsDto?,
    ): String {
        val nowMs = timeProvider.currentTimeMillis()
        val batchId = formatBatchTimestamp(nowMs)
        ledgerDao.upsert(
            SchoolRunLedgerBatchEntity(
                batchId = batchId,
                accountId = accountId,
                direction = direction.code,
                requestedDays = requestedDays,
                recordIdsJson = encodeRecordIds(allIds),
                recordCount = allIds.size,
                validCount = validCount,
                invalidCount = invalidCount,
                validRunsBefore = statsBefore?.validRuns,
                validRunsAfter = statsAfter?.validRuns,
                source = SchoolRunRepository.LEDGER_SOURCE_UPLOAD,
                createdAtEpochMs = nowMs,
            ),
        )
        return batchId
    }

    suspend fun removeIdsFromLedger(accountId: String, deletedIds: Set<String>) {
        val batches = ledgerDao.getByAccount(accountId)
        for (batch in batches) {
            val original = decodeRecordIds(batch.recordIdsJson)
            val kept = original.filter { it !in deletedIds }
            if (kept.size == original.size) continue
            if (kept.isEmpty()) {
                ledgerDao.deleteBatch(accountId, batch.batchId)
            } else {
                ledgerDao.upsert(batch.copy(recordIdsJson = encodeRecordIds(kept), recordCount = kept.size))
            }
        }
    }

    suspend fun deleteRecordsSafely(accountId: String, recordIds: List<String>): AppResult<DeleteExecutionSummary> {
        val uniqueIds = recordIds.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) {
            return AppResult.Success(DeleteExecutionSummary(0, 0, 0, 0, null, null, null, null))
        }
        return accountRepository.withValidSession(accountId) { account, token ->
            val before = (apiClient.getMyStats(account.peBaseUrl, token) as? AppResult.Success)?.data
            val outcome = executeVerifiedDeletions(account, token, uniqueIds)
            if (outcome.deletedIds.isNotEmpty()) {
                removeIdsFromLedger(account.id, outcome.deletedIds)
            }
            val after = (apiClient.getMyStats(account.peBaseUrl, token) as? AppResult.Success)?.data
            AppResult.Success(buildDeleteSummary(outcome, before, after))
        }
    }

    suspend fun rollbackBatches(
        accountId: String,
        batchId: String? = null,
        rollbackAll: Boolean = false,
    ): AppResult<DeleteExecutionSummary> = accountRepository.withValidSession(accountId) { account, token ->
        val batches = ledgerDao.getByAccount(account.id)
        if (batches.isEmpty()) {
            return@withValidSession AppResult.Failure(DomainError.Validation("当前账号操作账本为空，无可回滚批次"))
        }
        val targets = when {
            !batchId.isNullOrBlank() -> batches.filter { it.batchId == batchId }
            rollbackAll -> batches
            else -> batches.take(1)
        }
        if (targets.isEmpty()) {
            return@withValidSession AppResult.Failure(DomainError.Validation("未找到指定的操作批次"))
        }
        val targetIds = targets.flatMap { decodeRecordIds(it.recordIdsJson) }.distinct()
        val before = (apiClient.getMyStats(account.peBaseUrl, token) as? AppResult.Success)?.data
        val outcome = executeVerifiedDeletions(account, token, targetIds)
        updateBatchesAfterRollback(account.id, targets, outcome.failedIds + outcome.skippedForeignIds)
        val after = (apiClient.getMyStats(account.peBaseUrl, token) as? AppResult.Success)?.data
        AppResult.Success(buildDeleteSummary(outcome, before, after))
    }

    suspend fun auditLedger(accountId: String, zoneId: ZoneId = ZoneId.systemDefault()): AppResult<LedgerAuditReport> {
        val snapshot = when (val res = fetchServerRecordsInternal(accountId)) {
            is AppResult.Failure -> return res
            is AppResult.Success -> res.data
        }
        val batches = ledgerDao.getByAccount(accountId)
        val ledgerIds = batches.flatMap { decodeRecordIds(it.recordIdsJson) }
        val ledgerSet = ledgerIds.toSet()
        val serverIds = snapshot.records.map { it.id }.toSet()
        val byDate = snapshot.records.groupBy { rec ->
            Instant.ofEpochMilli(rec.startTime).atZone(zoneId).toLocalDate()
        }
        return AppResult.Success(
            LedgerAuditReport(
                serverTotalRuns = snapshot.stats.totalRuns,
                serverValidRuns = snapshot.stats.validRuns,
                serverListedCount = snapshot.records.size,
                serverListedValidCount = snapshot.records.count { it.valid },
                coveredDatesCount = byDate.size,
                duplicateDatesCount = byDate.values.count { it.size > 1 },
                ledgerTotalEntries = ledgerIds.size,
                ledgerUniqueEntries = ledgerSet.size,
                orphanIds = ledgerIds.filter { it !in serverIds }.distinct(),
                unregisteredServerIds = snapshot.records.map { it.id }.filter { it !in ledgerSet },
                serverRecordsTruncatedWarning = snapshot.countMismatchWarning,
            ),
        )
    }

    suspend fun pruneLedger(
        accountId: String,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): AppResult<LedgerPruneSummary> {
        val snapshot = when (val res = fetchServerRecordsInternal(accountId)) {
            is AppResult.Failure -> return res
            is AppResult.Success -> res.data
        }
        val serverIdSet = snapshot.records.map { it.id }.toSet()
        val batches = ledgerDao.getByAccount(accountId)
        val seen = HashSet<String>()
        var removed = 0
        for (batch in batches) {
            val original = decodeRecordIds(batch.recordIdsJson)
            val kept = original.filter { id -> id in serverIdSet && seen.add(id) }
            removed += original.size - kept.size
            if (kept.isEmpty()) {
                ledgerDao.deleteBatch(accountId, batch.batchId)
            } else if (kept.size != original.size) {
                ledgerDao.upsert(batch.copy(recordIdsJson = encodeRecordIds(kept), recordCount = kept.size))
            }
        }
        val auditAfter = when (val res = auditLedger(accountId, zoneId)) {
            is AppResult.Failure -> return res
            is AppResult.Success -> res.data
        }
        return AppResult.Success(LedgerPruneSummary(removedEntriesCount = removed, auditAfter = auditAfter))
    }

    suspend fun adoptFromServer(accountId: String, applyToLedger: Boolean = true): AppResult<AdoptFingerprintResult> {
        val snapshot = when (val res = fetchServerRecordsInternal(accountId)) {
            is AppResult.Failure -> return res
            is AppResult.Success -> res.data
        }
        val largest = SchoolRunRuleResolver.extractFingerprintGroups(snapshot.records).firstOrNull()
            ?: return AppResult.Success(AdoptFingerprintResult(group = null, registeredBatchId = null))
        var batchId: String? = null
        if (applyToLedger) {
            val nowMs = timeProvider.currentTimeMillis()
            val generatedId = "adopted-${formatBatchTimestamp(nowMs)}"
            val ids = largest.records.map { it.id }
            ledgerDao.upsert(
                SchoolRunLedgerBatchEntity(
                    batchId = generatedId,
                    accountId = accountId,
                    direction = SchoolRunRepository.LEDGER_DIRECTION_ADOPTED,
                    requestedDays = ids.size,
                    recordIdsJson = encodeRecordIds(ids),
                    recordCount = ids.size,
                    validCount = largest.records.count { it.valid },
                    invalidCount = largest.records.count { !it.valid },
                    validRunsBefore = snapshot.stats.validRuns,
                    validRunsAfter = snapshot.stats.validRuns,
                    source = SchoolRunRepository.LEDGER_SOURCE_FINGERPRINT,
                    createdAtEpochMs = nowMs,
                ),
            )
            batchId = generatedId
        }
        return AppResult.Success(AdoptFingerprintResult(group = largest, registeredBatchId = batchId))
    }

    suspend fun forgetLedger(accountId: String) {
        ledgerDao.deleteAllForAccount(accountId)
    }

    private suspend fun fetchServerRecordsInternal(accountId: String): AppResult<ServerRecordsSnapshot> =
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

    private enum class SingleDeleteStatus {
        DELETED,
        GONE,
        FOREIGN,
        FAILED,
    }

    private suspend fun executeVerifiedDeletions(
        account: SchoolRunAccountEntity,
        token: String,
        recordIds: List<String>,
    ): VerifiedDeletionOutcome {
        val deletedIds = HashSet<String>()
        val skippedForeignIds = HashSet<String>()
        val failedIds = HashSet<String>()
        var gone = 0

        for (rid in recordIds) {
            when (verifyAndDeleteSingle(account, token, rid)) {
                SingleDeleteStatus.DELETED -> deletedIds.add(rid)
                SingleDeleteStatus.GONE -> gone++
                SingleDeleteStatus.FOREIGN -> skippedForeignIds.add(rid)
                SingleDeleteStatus.FAILED -> failedIds.add(rid)
            }
        }
        return VerifiedDeletionOutcome(
            deletedIds = deletedIds,
            goneCount = gone,
            skippedForeignCount = skippedForeignIds.size,
            skippedForeignIds = skippedForeignIds,
            failedCount = failedIds.size,
            failedIds = failedIds,
        )
    }

    private suspend fun verifyAndDeleteSingle(
        account: SchoolRunAccountEntity,
        token: String,
        recordId: String,
    ): SingleDeleteStatus {
        val record = when (val res = apiClient.getRecord(account.peBaseUrl, token, recordId)) {
            is AppResult.Failure -> return SingleDeleteStatus.FAILED
            is AppResult.Success -> res.data
        }
        return when {
            record == null -> SingleDeleteStatus.GONE
            record.studentId.isNotBlank() && record.studentId != account.studentNo -> SingleDeleteStatus.FOREIGN
            else -> when (val del = apiClient.deleteRecord(account.peBaseUrl, token, recordId)) {
                is AppResult.Success -> if (del.data) SingleDeleteStatus.DELETED else SingleDeleteStatus.FAILED
                is AppResult.Failure -> SingleDeleteStatus.FAILED
            }
        }
    }

    private suspend fun updateBatchesAfterRollback(
        accountId: String,
        targets: List<SchoolRunLedgerBatchEntity>,
        remainingIds: Set<String>,
    ) {
        for (batch in targets) {
            val kept = decodeRecordIds(batch.recordIdsJson).filter { it in remainingIds }
            if (kept.isEmpty()) {
                ledgerDao.deleteBatch(accountId, batch.batchId)
            } else {
                ledgerDao.upsert(batch.copy(recordIdsJson = encodeRecordIds(kept), recordCount = kept.size))
            }
        }
    }

    private fun buildDeleteSummary(
        outcome: VerifiedDeletionOutcome,
        before: SchoolRunStatsDto?,
        after: SchoolRunStatsDto?,
    ): DeleteExecutionSummary = DeleteExecutionSummary(
        deletedCount = outcome.deletedIds.size,
        alreadyGoneCount = outcome.goneCount,
        skippedForeignCount = outcome.skippedForeignCount,
        failedCount = outcome.failedCount,
        validRunsBefore = before?.validRuns,
        validRunsAfter = after?.validRuns,
        totalRunsBefore = before?.totalRuns,
        totalRunsAfter = after?.totalRuns,
    )

    private fun toLedgerBatchItem(entity: SchoolRunLedgerBatchEntity): LedgerBatchItem = LedgerBatchItem(
        batchId = entity.batchId,
        accountId = entity.accountId,
        direction = entity.direction,
        requestedDays = entity.requestedDays,
        recordIds = decodeRecordIds(entity.recordIdsJson),
        validCount = entity.validCount,
        invalidCount = entity.invalidCount,
        validRunsBefore = entity.validRunsBefore,
        validRunsAfter = entity.validRunsAfter,
        source = entity.source,
        createdAtEpochMs = entity.createdAtEpochMs,
    )

    private fun encodeRecordIds(ids: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), ids)

    private fun decodeRecordIds(raw: String): List<String> =
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), raw) }.getOrDefault(emptyList())

    private fun formatBatchTimestamp(epochMs: Long): String =
        BATCH_ID_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

    private companion object {
        val BATCH_ID_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.US)
    }
}
