package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.byebyeocsnative.TikuEndpointPolicy
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuBudget
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuCacheKeys
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuCachePolicy
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuDiscoveredModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuError
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuModelSpec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuNativeResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuQuestionInput
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuSolveResponse
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuTestResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import java.net.InetAddress
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class TikuSolveOutcome(
    val answer: String,
    val fromCache: Boolean,
    val cacheEntryId: String?,
    val totalTokens: Long,
    val usageComplete: Boolean,
)

data class TikuUsageSummary(
    val totalQueries: Int = 0,
    val cacheHits: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalTokens: Long = 0L,
    val incompleteCount: Int = 0,
) {
    val cacheHitRate: Float
        get() = if (totalQueries == 0) 0f else cacheHits.toFloat() / totalQueries.toFloat()
}

data class TikuModelDraft(
    val modelId: String = "",
    val displayName: String,
    val protocol: String,
    val vendor: String = "",
    val baseUrl: String,
    val upstreamModel: String,
    val plainApiKey: String? = null,
    val vision: Boolean = false,
    val audio: Boolean = false,
    val toolCall: Boolean = false,
    val reasoning: Boolean = false,
    val contextLength: Int = 0,
    val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    val allowLoopback: Boolean = false,
    val allowPrivateLan: Boolean = false,
    val disabled: Boolean = false,
    val slotRole: String = TikuSlotRole.NONE,
) {
    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS = 2048
    }
}

@Serializable
private data class DiscoveredModelsPayload(val models: List<TikuDiscoveredModel> = emptyList())

@Serializable
private data class ReachablePayload(val reachable: Boolean = false)

/**
 * 基于 `ByebyeOCS-Tiku` L1 无状态 `solver` + Room 持久化构建的多协议 AI 题库仓库。
 */
@Singleton
class TikuRepository @Inject constructor(
    private val modelDao: TikuModelDao,
    private val cacheDao: TikuCacheDao,
    private val solveAuditor: TikuSolveAuditor,
    private val secretCipher: TikuSecretCipher,
    private val nativeGateway: NativeCoreGateway,
    private val hostTransport: OkHttpHostTransport,
    private val accessGuard: StudyAccessGuard,
    private val json: Json,
    private val timeProvider: TimeProvider,
) {
    fun observeModels(): Flow<List<TikuModelEntity>> = modelDao.observeAll()

    fun observeActiveCache(): Flow<List<TikuCacheEntryEntity>> = cacheDao.observeActiveEntries()

    fun observeUsageSummary(): Flow<TikuUsageSummary> = solveAuditor.observeUsageSummary()

    /** 保存或更新模型配置，API Key 使用 Tink AEAD 加密落库并刷新传输策略。 */
    suspend fun saveModel(draft: TikuModelDraft): AppResult<TikuModelEntity> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val validationError = validateDraft(draft)
        if (validationError != null) {
            return AppResult.Failure(validationError)
        }
        val id = draft.modelId.trim().ifEmpty { "mdl_${UUID.randomUUID().toString().take(SHORT_ID_LEN)}" }
        val existing = modelDao.getById(id)
        val (encryptedKey, maskedKey) = resolveEncryptedKey(id, draft.plainApiKey, existing)
        if (encryptedKey.isNullOrBlank() && draft.protocol != PROTOCOL_OLLAMA) {
            return AppResult.Failure(DomainError.Validation("当前协议必须填写 API Key"))
        }

        val nowMs = timeProvider.currentTimeMillis()
        val entity = buildModelEntity(id, draft, existing, encryptedKey, maskedKey, nowMs)
        modelDao.upsert(entity)
        val resolvedRole = resolveTargetSlotRole(draft.slotRole, entity.slotRole)
        if (resolvedRole != entity.slotRole) {
            modelDao.setUniqueSlotRole(id, resolvedRole, nowMs)
        }
        syncTransportEndpointPolicy()
        return AppResult.Success(entity.copy(slotRole = resolvedRole))
    }

    suspend fun assignSlotRole(modelId: String, role: String) {
        if (!accessGuard.isAllowed()) return
        modelDao.setUniqueSlotRole(modelId, role, timeProvider.currentTimeMillis())
    }

    suspend fun setModelDisabled(modelId: String, disabled: Boolean) {
        if (!accessGuard.isAllowed()) return
        val current = modelDao.getById(modelId) ?: return
        modelDao.upsert(current.copy(disabled = disabled, updatedAtMs = timeProvider.currentTimeMillis()))
    }

    suspend fun deleteModel(modelId: String) {
        if (!accessGuard.isAllowed()) return
        modelDao.deleteById(modelId)
        syncTransportEndpointPolicy()
    }

    suspend fun checkReachability(
        protocol: String,
        baseUrl: String,
        apiKey: String,
        allowLoopback: Boolean,
        allowPrivateLan: Boolean,
        existingModelId: String? = null,
    ): AppResult<Boolean> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val tempUrl = validateProbeUrl(baseUrl, allowLoopback, allowPrivateLan)
            ?: return AppResult.Failure(DomainError.Validation(URL_POLICY_ERROR_MSG))
        val effectiveKey = resolveEffectiveApiKey(apiKey, existingModelId)
        syncTransportEndpointPolicy(extraAllowed = Triple(tempUrl, allowLoopback, allowPrivateLan))
        return try {
            val payload = buildJsonObject {
                put("protocol", protocol)
                put("base_url", baseUrl.trim().trimEnd('/'))
                if (effectiveKey.isNotBlank()) put("api_key", effectiveKey)
            }
            when (
                val res = nativeGateway.invokeTiku<ReachablePayload>(
                    method = "upstream.check_reachability",
                    payload = payload,
                    timeoutMs = REACHABILITY_TIMEOUT_MS,
                )
            ) {
                is TikuNativeResult.Success -> AppResult.Success(res.data.reachable)
                is TikuNativeResult.Failure -> AppResult.Failure(mapTikuError(res.error))
            }
        } finally {
            withContext(NonCancellable) { syncTransportEndpointPolicy() }
        }
    }

    suspend fun discoverModels(
        protocol: String,
        baseUrl: String,
        apiKey: String,
        vendor: String,
        allowLoopback: Boolean,
        allowPrivateLan: Boolean,
        existingModelId: String? = null,
    ): AppResult<List<TikuDiscoveredModel>> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val tempUrl = validateProbeUrl(baseUrl, allowLoopback, allowPrivateLan)
            ?: return AppResult.Failure(DomainError.Validation(URL_POLICY_ERROR_MSG))
        val effectiveKey = resolveEffectiveApiKey(apiKey, existingModelId)
        syncTransportEndpointPolicy(extraAllowed = Triple(tempUrl, allowLoopback, allowPrivateLan))
        return try {
            val payload = buildJsonObject {
                put("protocol", protocol)
                put("base_url", baseUrl.trim().trimEnd('/'))
                if (effectiveKey.isNotBlank()) put("api_key", effectiveKey)
                if (vendor.isNotBlank()) {
                    put("vendor", vendor.trim())
                    put("enrich_vendor", vendor.trim())
                }
            }
            when (
                val res = nativeGateway.invokeTiku<DiscoveredModelsPayload>(
                    method = "upstream.discover_models",
                    payload = payload,
                    timeoutMs = DISCOVER_TIMEOUT_MS,
                )
            ) {
                is TikuNativeResult.Success -> AppResult.Success(res.data.models)
                is TikuNativeResult.Failure -> AppResult.Failure(mapTikuError(res.error))
            }
        } finally {
            withContext(NonCancellable) { syncTransportEndpointPolicy() }
        }
    }

    suspend fun testModel(modelId: String, kind: String, confirmCost: Boolean): AppResult<TikuTestResult> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val entity = modelDao.getById(modelId)
            ?: return AppResult.Failure(DomainError.NotFound("未找到目标模型配置"))
        syncTransportEndpointPolicy()
        val payload = buildJsonObject {
            put("target", json.encodeToJsonElement(toModelSpec(entity)))
            put("kind", kind)
            put("confirm_cost", confirmCost)
        }
        val nowMs = timeProvider.currentTimeMillis()
        return when (
            val res = nativeGateway.invokeTiku<TikuTestResult>(
                method = "upstream.test_endpoint",
                payload = payload,
                timeoutMs = TEST_ENDPOINT_TIMEOUT_MS,
            )
        ) {
            is TikuNativeResult.Success -> {
                val ok = if (kind == "functional") res.data.functional else res.data.reachable
                solveAuditor.recordModelTest(modelId, kind, ok, res.data.errorCode, res.data.latencyMs, nowMs)
                AppResult.Success(res.data)
            }

            is TikuNativeResult.Failure -> {
                solveAuditor.recordModelTest(modelId, kind, ok = false, res.error.code, latencyMs = 0L, nowMs)
                AppResult.Failure(mapTikuError(res.error))
            }
        }
    }

    suspend fun solveQuestion(
        question: TikuQuestionInput,
        cacheScopeKey: String,
        forceRefresh: Boolean = false,
        cacheTtlDays: Int = DEFAULT_CACHE_TTL_DAYS,
    ): AppResult<TikuSolveOutcome> {
        val accessErr = accessGuard.requireAllowed()
        if (accessErr != null) return AppResult.Failure(accessErr)
        val slots = resolveConfiguredSlots()
            ?: return AppResult.Failure(
                DomainError.NotFound("尚未配置默认答题模型，请先前往「题库与模型」添加并指定默认槽位"),
            )
        syncTransportEndpointPolicy()
        val scopeKey = normalizeScopeKey(cacheScopeKey)
        val policy = TikuCachePolicy(allow = true, ttlDays = cacheTtlDays)
        val budget = TikuBudget(maxOutputTokens = slots.defaultModel.maxOutputTokens)
        val keys = computeCacheKeys(question, slots, scopeKey, budget, policy)
            ?: return AppResult.Failure(DomainError.Validation("题目规范化或缓存键计算失败"))

        val nowMs = timeProvider.currentTimeMillis()
        val requestId = "req_${UUID.randomUUID()}"
        val idempotencyKey = "idem_${UUID.randomUUID()}"
        val cachedHit = if (!forceRefresh) cacheDao.findActiveExact(keys.exactCacheKey, nowMs) else null
        return if (cachedHit != null) {
            solveAuditor.recordCacheHit(requestId, idempotencyKey, slots.defaultModel.id, MODE_CACHE_FIRST, nowMs)
            AppResult.Success(
                TikuSolveOutcome(
                    answer = cachedHit.answer,
                    fromCache = true,
                    cacheEntryId = cachedHit.id,
                    totalTokens = 0L,
                    usageComplete = true,
                ),
            )
        } else {
            val precomputed = if (!forceRefresh) solveAuditor.loadPrecomputedTranscripts(keys, nowMs) else emptyMap()
            val meta = TikuSolveAttemptMeta(
                requestId = requestId,
                idempotencyKey = idempotencyKey,
                mode = if (forceRefresh) MODE_ALWAYS_LLM else MODE_CACHE_FIRST,
                offeringId = slots.defaultModel.id,
                keys = keys,
                policy = policy,
                nowMs = nowMs,
            )
            solveAuditor.recordPendingRequest(meta)
            executeUpstreamSolve(meta, question, slots, scopeKey, budget, precomputed)
        }
    }

    suspend fun invalidateCacheEntry(entryId: String, reason: String = "user_requery"): Boolean {
        if (!accessGuard.isAllowed()) return false
        return cacheDao.invalidateExactAndLinkedAudio(entryId, timeProvider.currentTimeMillis(), reason)
    }

    suspend fun purgeExpiredCache() {
        if (!accessGuard.isAllowed()) return
        cacheDao.purgeExpiredCache(timeProvider.currentTimeMillis())
    }

    suspend fun syncTransportEndpointPolicy(extraAllowed: Triple<HttpUrl, Boolean, Boolean>? = null) {
        val allowedLoopback = mutableSetOf<String>()
        val allowedPrivate = mutableSetOf<String>()
        for (model in modelDao.getAll()) {
            val url = model.baseUrl.toHttpUrlOrNull() ?: continue
            val hostKey = "${url.host.lowercase()}:${url.port}"
            if (model.allowLoopback && OkHttpHostTransport.isLoopbackLiteral(url.host)) {
                allowedLoopback.add(hostKey)
            }
            if (model.allowPrivateLan) allowedPrivate.add(hostKey)
        }
        if (extraAllowed != null) {
            val (url, loopback, privateLan) = extraAllowed
            val hostKey = "${url.host.lowercase()}:${url.port}"
            if (loopback && OkHttpHostTransport.isLoopbackLiteral(url.host)) {
                allowedLoopback.add(hostKey)
            }
            if (privateLan) allowedPrivate.add(hostKey)
        }
        hostTransport.setTikuEndpointPolicy(buildEndpointPolicy(allowedLoopback, allowedPrivate))
    }

    private fun buildEndpointPolicy(allowedLoopback: Set<String>, allowedPrivate: Set<String>): TikuEndpointPolicy =
        AllowlistTikuEndpointPolicy(
            allowedLoopback = allowedLoopback.toSet(),
            allowedPrivate = allowedPrivate.toSet(),
        )

    private data class AllowlistTikuEndpointPolicy(val allowedLoopback: Set<String>, val allowedPrivate: Set<String>) :
        TikuEndpointPolicy {
        override fun isTargetAllowed(url: HttpUrl): Boolean {
            val host = url.host.lowercase()
            val hostKey = "$host:${url.port}"
            return when {
                OkHttpHostTransport.isAlwaysBlockedLiteral(host) -> false
                OkHttpHostTransport.isLoopbackLiteral(host) ->
                    hostKey in allowedLoopback &&
                        (url.isHttps || OkHttpHostTransport.isCleartextLoopbackLiteral(host))
                OkHttpHostTransport.isPrivateLiteral(host) -> url.isHttps && hostKey in allowedPrivate
                else -> url.isHttps
            }
        }

        override fun isResolvedAddressAllowed(url: HttpUrl, address: InetAddress): Boolean {
            val hostKey = "${url.host.lowercase()}:${url.port}"
            return when {
                OkHttpHostTransport.isAlwaysBlockedAddress(address) -> false
                OkHttpHostTransport.isFakeIpAddress(address) -> url.isHttps
                address.isLoopbackAddress ->
                    OkHttpHostTransport.isLoopbackLiteral(url.host) &&
                        hostKey in allowedLoopback &&
                        isTargetAllowed(url)
                OkHttpHostTransport.isPrivateNonFakeIpAddress(address) -> url.isHttps && hostKey in allowedPrivate
                else -> url.isHttps
            }
        }
    }

    private suspend fun executeUpstreamSolve(
        meta: TikuSolveAttemptMeta,
        question: TikuQuestionInput,
        slots: ResolvedSlots,
        scopeKey: String,
        budget: TikuBudget,
        precomputedTranscripts: Map<String, String>,
    ): AppResult<TikuSolveOutcome> {
        val payload = buildJsonObject {
            put("request_id", meta.requestId)
            put("question", json.encodeToJsonElement(question))
            put("target", json.encodeToJsonElement(slots.defaultModel))
            slots.captionModel?.let { put("caption_slot", json.encodeToJsonElement(it)) }
            slots.audioModel?.let { put("audio_slot", json.encodeToJsonElement(it)) }
            put("budget", json.encodeToJsonElement(budget))
            put("cache_scope", "user")
            put("cache_scope_key", scopeKey)
            put("cache_policy", json.encodeToJsonElement(meta.policy))
            if (precomputedTranscripts.isNotEmpty()) {
                put("precomputed_transcripts", json.encodeToJsonElement(precomputedTranscripts))
            }
        }
        return when (
            val res = nativeGateway.invokeTiku<TikuSolveResponse>(
                method = "solver.solve",
                payload = payload,
            )
        ) {
            is TikuNativeResult.Success -> AppResult.Success(solveAuditor.persistSuccess(meta, res.data))
            is TikuNativeResult.Failure -> {
                solveAuditor.persistFailure(meta, res.error)
                AppResult.Failure(mapTikuError(res.error))
            }
        }
    }

    private suspend fun computeCacheKeys(
        question: TikuQuestionInput,
        slots: ResolvedSlots,
        scopeKey: String,
        budget: TikuBudget,
        policy: TikuCachePolicy,
    ): TikuCacheKeys? {
        val payload = buildJsonObject {
            put("question", json.encodeToJsonElement(question))
            put("target", json.encodeToJsonElement(slots.defaultModel))
            slots.captionModel?.let { put("caption_slot", json.encodeToJsonElement(it)) }
            slots.audioModel?.let { put("audio_slot", json.encodeToJsonElement(it)) }
            put("cache_scope", "user")
            put("cache_scope_key", scopeKey)
            put("budget", json.encodeToJsonElement(budget))
            put("cache_policy", json.encodeToJsonElement(policy))
        }
        return when (
            val res = nativeGateway.invokeTiku<TikuCacheKeys>(
                method = "question.cache_keys",
                payload = payload,
            )
        ) {
            is TikuNativeResult.Success -> res.data
            is TikuNativeResult.Failure -> null
        }
    }

    private fun validateProbeUrl(baseUrl: String, allowLoopback: Boolean, allowPrivateLan: Boolean): HttpUrl? {
        val parsed = baseUrl.trim().trimEnd('/').toHttpUrlOrNull() ?: return null
        return parsed.takeIf { isDraftUrlAllowed(it, allowLoopback, allowPrivateLan) }
    }

    private suspend fun resolveEffectiveApiKey(apiKey: String, existingModelId: String?): String {
        val trimmed = apiKey.trim()
        if (trimmed.isNotEmpty()) return trimmed
        val id = existingModelId?.trim().orEmpty()
        val existing = if (id.isNotEmpty()) modelDao.getById(id) else null
        val cipher = existing?.encryptedApiKey?.takeIf { it.isNotBlank() }
        return if (existing != null && cipher != null) {
            runCatching { secretCipher.decryptApiKey(existing.modelId, cipher) }.getOrDefault("")
        } else {
            ""
        }
    }

    private fun validateDraft(draft: TikuModelDraft): DomainError? {
        val baseUrl = draft.baseUrl.trim().trimEnd('/')
        val parsedUrl = baseUrl.toHttpUrlOrNull()
        return when {
            baseUrl.isEmpty() || draft.upstreamModel.trim().isEmpty() ->
                DomainError.Validation("服务地址与模型标识不能为空")
            parsedUrl == null -> DomainError.Validation("服务地址 URL 格式无效")
            !isDraftUrlAllowed(parsedUrl, draft.allowLoopback, draft.allowPrivateLan) ->
                DomainError.Validation(URL_POLICY_ERROR_MSG)
            else -> null
        }
    }

    private fun resolveEncryptedKey(
        modelId: String,
        plainApiKey: String?,
        existing: TikuModelEntity?,
    ): Pair<String?, String> {
        val trimmed = plainApiKey?.trim()
        return if (!trimmed.isNullOrEmpty()) {
            secretCipher.encryptApiKey(modelId, trimmed) to secretCipher.maskApiKey(trimmed)
        } else {
            existing?.encryptedApiKey to existing?.maskedApiKey.orEmpty()
        }
    }

    private fun buildModelEntity(
        id: String,
        draft: TikuModelDraft,
        existing: TikuModelEntity?,
        encryptedKey: String?,
        maskedKey: String,
        nowMs: Long,
    ): TikuModelEntity = TikuModelEntity(
        modelId = id,
        displayName = draft.displayName.trim().ifEmpty { draft.upstreamModel.trim() },
        protocol = draft.protocol,
        vendor = draft.vendor.trim(),
        baseUrl = draft.baseUrl.trim().trimEnd('/'),
        upstreamModel = draft.upstreamModel.trim(),
        encryptedApiKey = encryptedKey,
        maskedApiKey = maskedKey,
        vision = draft.vision,
        audio = draft.audio,
        toolCall = draft.toolCall,
        reasoning = draft.reasoning,
        contextLength = draft.contextLength.coerceAtLeast(0),
        maxOutputTokens = draft.maxOutputTokens.coerceIn(MIN_OUTPUT_TOKENS, MAX_OUTPUT_TOKENS),
        allowLoopback = draft.allowLoopback,
        allowPrivateLan = draft.allowPrivateLan,
        disabled = draft.disabled,
        slotRole = existing?.slotRole ?: TikuSlotRole.NONE,
        updatedAtMs = nowMs,
    )

    private suspend fun resolveTargetSlotRole(requestedRole: String, currentRole: String): String {
        val hasAnyDefault = modelDao.getAll().any { it.slotRole == TikuSlotRole.DEFAULT }
        return when {
            requestedRole != TikuSlotRole.NONE -> requestedRole
            !hasAnyDefault -> TikuSlotRole.DEFAULT
            else -> currentRole
        }
    }

    private suspend fun resolveConfiguredSlots(): ResolvedSlots? {
        val all = modelDao.getAll()
        val defaultEntity = all.firstOrNull { it.slotRole == TikuSlotRole.DEFAULT && !it.disabled } ?: return null
        val captionEntity = all.firstOrNull { it.slotRole == TikuSlotRole.CAPTION && !it.disabled }
        val audioEntity = all.firstOrNull { it.slotRole == TikuSlotRole.TRANSCRIBE && !it.disabled }
        return ResolvedSlots(
            defaultModel = toModelSpec(defaultEntity),
            captionModel = captionEntity?.let(::toModelSpec),
            audioModel = audioEntity?.let(::toModelSpec),
        )
    }

    private fun toModelSpec(entity: TikuModelEntity): TikuModelSpec {
        val plainKey = entity.encryptedApiKey?.takeIf { it.isNotBlank() }?.let { cipher ->
            runCatching { secretCipher.decryptApiKey(entity.modelId, cipher) }.getOrDefault("")
        }.orEmpty()
        return TikuModelSpec(
            id = entity.modelId,
            displayName = entity.displayName,
            protocol = entity.protocol,
            vendor = entity.vendor,
            baseUrl = entity.baseUrl,
            apiKey = plainKey,
            model = entity.upstreamModel,
            vision = entity.vision,
            audio = entity.audio,
            toolCall = entity.toolCall,
            reasoning = entity.reasoning,
            context = entity.contextLength,
            disabled = entity.disabled,
            maxOutputTokens = entity.maxOutputTokens,
        )
    }

    private fun isDraftUrlAllowed(url: HttpUrl, allowLoopback: Boolean, allowPrivateLan: Boolean): Boolean {
        val host = url.host.lowercase()
        return when {
            OkHttpHostTransport.isAlwaysBlockedLiteral(host) -> false
            OkHttpHostTransport.isLoopbackLiteral(host) ->
                allowLoopback && (url.isHttps || OkHttpHostTransport.isCleartextLoopbackLiteral(host))
            OkHttpHostTransport.isPrivateLiteral(host) -> allowPrivateLan && url.isHttps
            else -> url.isHttps
        }
    }

    private fun normalizeScopeKey(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length >= MIN_SCOPE_KEY_LEN) trimmed else "utb_scope_$trimmed".padEnd(MIN_SCOPE_KEY_LEN, '0')
    }

    private fun mapTikuError(error: TikuError): DomainError {
        val msg = error.message.ifBlank { error.code.ifBlank { "题库请求失败" } }
        return when (error.code) {
            "upstream_rate_limited" -> DomainError.RateLimited(msg)
            "model_auth_failed" -> DomainError.Unauthorized(msg)
            "vision_unsupported", "audio_unsupported" -> DomainError.Unsupported(msg)
            "model_not_configured" -> DomainError.NotFound(msg)
            else -> DomainError.Network(msg)
        }
    }

    private data class ResolvedSlots(
        val defaultModel: TikuModelSpec,
        val captionModel: TikuModelSpec?,
        val audioModel: TikuModelSpec?,
    )

    companion object {
        const val PROTOCOL_OPENAI = "openai-chat"
        const val PROTOCOL_ANTHROPIC = "anthropic-messages"
        const val PROTOCOL_GEMINI = "gemini-generate-content"
        const val PROTOCOL_OLLAMA = "ollama-chat"

        private const val URL_POLICY_ERROR_MSG =
            "服务地址不符合安全要求：公网与局域网需使用 HTTPS（局域网需开启对应开关），本机明文 HTTP 仅支持 localhost / 127.0.0.1 并需开启回环访问"
        private const val MODE_CACHE_FIRST = "cache_first"
        private const val MODE_ALWAYS_LLM = "always_llm"
        private const val DEFAULT_CACHE_TTL_DAYS = 7
        private const val SHORT_ID_LEN = 8
        private const val MIN_SCOPE_KEY_LEN = 8
        private const val MIN_OUTPUT_TOKENS = 64
        private const val MAX_OUTPUT_TOKENS = 32_768
        private const val REACHABILITY_TIMEOUT_MS = 15_000L
        private const val DISCOVER_TIMEOUT_MS = 20_000L
        private const val TEST_ENDPOINT_TIMEOUT_MS = 35_000L
    }
}
