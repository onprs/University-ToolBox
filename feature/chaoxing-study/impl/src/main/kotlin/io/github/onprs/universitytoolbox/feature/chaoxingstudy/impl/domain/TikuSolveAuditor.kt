package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuCacheKeys
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuCachePolicy
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuCall
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuError
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuSolveResponse
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuTranscriptResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuAudioTranscriptionEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuAuditDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheAudioLinkEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelCallEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelTestEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuQueryFactEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuRequestEntity
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

internal data class TikuSolveAttemptMeta(
    val requestId: String,
    val idempotencyKey: String,
    val mode: String,
    val offeringId: String,
    val keys: TikuCacheKeys,
    val policy: TikuCachePolicy,
    val nowMs: Long,
)

/**
 * 负责 AI 题库求解结果的精确缓存写回、音频转写缓存写回与权威 Token 用量审计落库。
 */
@Singleton
class TikuSolveAuditor @Inject constructor(
    private val cacheDao: TikuCacheDao,
    private val auditDao: TikuAuditDao,
    private val json: Json,
) {
    internal fun observeUsageSummary(): Flow<TikuUsageSummary> = combine(
        auditDao.observeRecentFacts(USAGE_QUERY_LIMIT),
        auditDao.observeRecentCalls(USAGE_CALL_LIMIT),
    ) { facts, calls ->
        TikuUsageSummary(
            totalQueries = facts.size,
            cacheHits = facts.count { it.cacheHit },
            totalInputTokens = calls.sumOf { it.inputTokens ?: 0L },
            totalOutputTokens = calls.sumOf { it.outputTokens ?: 0L },
            totalTokens = calls.sumOf { it.totalTokens ?: 0L },
            incompleteCount = facts.count { !it.usageComplete && !it.cacheHit },
        )
    }

    internal suspend fun recordModelTest(
        modelId: String,
        kind: String,
        ok: Boolean,
        errorCode: String,
        latencyMs: Long,
        nowMs: Long,
    ) {
        auditDao.insertModelTest(
            TikuModelTestEntity(
                id = UUID.randomUUID().toString(),
                modelId = modelId,
                kind = kind,
                ok = ok,
                errorCode = errorCode,
                latencyMs = latencyMs,
                createdAtMs = nowMs,
            ),
        )
    }

    internal suspend fun recordCacheHit(
        requestId: String,
        idempotencyKey: String,
        offeringId: String,
        mode: String,
        nowMs: Long,
    ) {
        auditDao.insertQueryFact(
            TikuQueryFactEntity(
                requestId = requestId,
                idempotencyKey = idempotencyKey,
                offeringId = offeringId,
                mode = mode,
                cacheHit = true,
                status = "cache_hit",
                errorCode = "",
                totalTokens = 0L,
                usageComplete = true,
                latencyMs = 0L,
                createdAtMs = nowMs,
            ),
        )
    }

    internal suspend fun recordPendingRequest(meta: TikuSolveAttemptMeta) {
        auditDao.upsertRequest(
            TikuRequestEntity(
                idempotencyKey = meta.idempotencyKey,
                requestId = meta.requestId,
                fingerprint = meta.keys.exactCacheKey,
                state = "pending",
                responseJson = null,
                errorCode = "",
                createdAtMs = meta.nowMs,
            ),
        )
    }

    internal suspend fun persistSuccess(meta: TikuSolveAttemptMeta, response: TikuSolveResponse): TikuSolveOutcome {
        persistModelCalls(meta.requestId, response.usage.calls, meta.nowMs)
        persistNewTranscripts(meta, response.newTranscripts)
        val cacheEntryId = saveExactCacheIfCacheable(meta, response)
        val totalTokens = response.usage.totalTokens ?: 0L

        auditDao.upsertRequest(
            TikuRequestEntity(
                idempotencyKey = meta.idempotencyKey,
                requestId = meta.requestId,
                fingerprint = meta.keys.exactCacheKey,
                state = "completed",
                responseJson = json.encodeToString(response),
                errorCode = "",
                createdAtMs = meta.nowMs,
            ),
        )
        auditDao.insertQueryFact(
            TikuQueryFactEntity(
                requestId = meta.requestId,
                idempotencyKey = meta.idempotencyKey,
                offeringId = meta.offeringId,
                mode = meta.mode,
                cacheHit = false,
                status = response.status,
                errorCode = "",
                totalTokens = totalTokens,
                usageComplete = response.usage.complete,
                latencyMs = response.latencyMs,
                createdAtMs = meta.nowMs,
            ),
        )
        return TikuSolveOutcome(
            answer = response.answer,
            fromCache = false,
            cacheEntryId = cacheEntryId,
            totalTokens = totalTokens,
            usageComplete = response.usage.complete,
        )
    }

    internal suspend fun persistFailure(meta: TikuSolveAttemptMeta, error: TikuError) {
        val detailsObj = error.details as? JsonObject
        val partialCalls = detailsObj?.get("partial_calls")?.let { elem ->
            runCatching { json.decodeFromJsonElement<List<TikuCall>>(elem) }.getOrNull()
        }.orEmpty()
        val partialTranscripts = detailsObj?.get("new_transcripts")?.let { elem ->
            runCatching { json.decodeFromJsonElement<List<TikuTranscriptResult>>(elem) }.getOrNull()
        }.orEmpty()

        persistModelCalls(meta.requestId, partialCalls, meta.nowMs)
        persistNewTranscripts(meta, partialTranscripts)

        val partialTokens = partialCalls.sumOf { it.totalTokens ?: 0L }
        auditDao.upsertRequest(
            TikuRequestEntity(
                idempotencyKey = meta.idempotencyKey,
                requestId = meta.requestId,
                fingerprint = meta.keys.exactCacheKey,
                state = "failed",
                responseJson = null,
                errorCode = error.code,
                createdAtMs = meta.nowMs,
            ),
        )
        auditDao.insertQueryFact(
            TikuQueryFactEntity(
                requestId = meta.requestId,
                idempotencyKey = meta.idempotencyKey,
                offeringId = meta.offeringId,
                mode = meta.mode,
                cacheHit = false,
                status = "failed",
                errorCode = error.code,
                totalTokens = partialTokens,
                usageComplete = false,
                latencyMs = 0L,
                createdAtMs = meta.nowMs,
            ),
        )
    }

    internal suspend fun loadPrecomputedTranscripts(keys: TikuCacheKeys, nowMs: Long): Map<String, String> {
        if (keys.audioTranscriptionKeys.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (audioKey in keys.audioTranscriptionKeys) {
            val cached = cacheDao.findActiveAudioTranscription(audioKey.cacheKey, nowMs)
            if (cached != null && cached.transcript.isNotBlank()) {
                result[audioKey.cacheKey] = cached.transcript
            }
        }
        return result
    }

    private suspend fun saveExactCacheIfCacheable(meta: TikuSolveAttemptMeta, response: TikuSolveResponse): String? {
        if (!response.cacheable || response.answer.isBlank()) return null
        val entryId = UUID.randomUUID().toString()
        val expiresAtMs = meta.nowMs + meta.policy.ttlDays * MILLIS_PER_DAY
        val entry = TikuCacheEntryEntity(
            id = entryId,
            cacheKey = meta.keys.exactCacheKey,
            offeringId = meta.offeringId,
            promptVersion = meta.keys.promptVersion,
            normVersion = meta.keys.normalizationVersion,
            scope = meta.keys.scope,
            scopeKeyHash = meta.keys.scopeKeyHash,
            questionTitle = meta.keys.prepared.titleText,
            questionOptions = meta.keys.prepared.canonicalOptions,
            questionType = meta.keys.prepared.type,
            imagesDigest = meta.keys.prepared.imagesDigest,
            audiosDigest = meta.keys.prepared.audiosDigest,
            answer = response.answer,
            sourceRequestId = meta.requestId,
            expiresAtMs = expiresAtMs,
            createdAtMs = meta.nowMs,
        )
        val links = meta.keys.prepared.audioDigests.map { digest ->
            TikuCacheAudioLinkEntity(
                cacheEntryId = entryId,
                audioDigest = digest,
                scope = meta.keys.scope,
                scopeKeyHash = meta.keys.scopeKeyHash,
            )
        }
        cacheDao.saveExactCacheWithAudioLinks(entry, links)
        return entryId
    }

    private suspend fun persistModelCalls(requestId: String, calls: List<TikuCall>, nowMs: Long) {
        if (calls.isEmpty()) return
        auditDao.insertModelCalls(
            calls.map { call ->
                TikuModelCallEntity(
                    id = UUID.randomUUID().toString(),
                    requestId = requestId,
                    modelId = call.modelId,
                    slot = call.slot,
                    status = call.status,
                    errorCode = call.errorCode,
                    inputTokens = call.inputTokens,
                    outputTokens = call.outputTokens,
                    totalTokens = call.totalTokens,
                    cacheReadTokens = call.cacheReadTokens,
                    cacheWriteTokens = call.cacheWriteTokens,
                    usageComplete = call.usageComplete,
                    latencyMs = call.latencyMs,
                    createdAtMs = nowMs,
                )
            },
        )
    }

    private suspend fun persistNewTranscripts(meta: TikuSolveAttemptMeta, transcripts: List<TikuTranscriptResult>) {
        val expiresAtMs = meta.nowMs + meta.policy.ttlDays * MILLIS_PER_DAY
        for (item in transcripts) {
            if (!item.cacheable || item.cacheKey.isBlank() || item.transcript.isBlank()) continue
            cacheDao.insertAudioTranscription(
                TikuAudioTranscriptionEntity(
                    id = UUID.randomUUID().toString(),
                    cacheKey = item.cacheKey,
                    scope = meta.keys.scope,
                    scopeKeyHash = meta.keys.scopeKeyHash,
                    audioDigest = item.audioDigest,
                    modelId = item.modelId,
                    promptVersion = item.promptVersion,
                    transcript = item.transcript,
                    sourceRequestId = meta.requestId,
                    expiresAtMs = expiresAtMs,
                    createdAtMs = meta.nowMs,
                ),
            )
        }
    }

    private companion object {
        const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        const val USAGE_QUERY_LIMIT = 500
        const val USAGE_CALL_LIMIT = 1000
    }
}
