package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityDetailDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityEvaluateListDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityEvaluateRequestDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListItemDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListQueryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityMemberListDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityNoticeListDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialFieldDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMaterialAnswerDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMyActivityListResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuNativeCallResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuOperationResultDto
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * 活动报名结果：区分直接成功、需要填写报名材料表单以及错误。
 */
sealed interface PocketUniJoinOutcome {
    data class Success(val message: String) : PocketUniJoinOutcome

    data class MaterialsRequired(val fields: List<PuJoinMaterialFieldDto>) : PocketUniJoinOutcome

    data class Failure(val error: DomainError) : PocketUniJoinOutcome
}

@Serializable
private data class PuActivityListWrapperDto(val list: List<PuActivityListItemDto> = emptyList())

/**
 * 第二课堂活动查询、详情、报名材料、收藏、我的活动、待办及公告/成员/评价仓储。
 */
@Singleton
class PocketUniActivityRepository @Inject constructor(
    private val gateway: PocketUniNativeGateway,
    private val accountRepository: PocketUniAccountRepository,
) {
    val categoryCache: PocketUniActivityCategoryCache = accountRepository.categoryCache
    private val inFlightEnrichKeys = ConcurrentHashMap.newKeySet<Pair<String, Long>>()

    suspend fun getCreditName(accountId: String): String = accountRepository.getCreditName(accountId)

    suspend fun listActivities(accountId: String, query: PuActivityListQueryDto): AppResult<PuActivityListResultDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = gateway.json.encodeToJsonElement(query)
            gateway.invokeForAccount(accountId, "activity.list", payload, account.device)
        }

    suspend fun getActivityFilters(accountId: String, puType: Int = 0): AppResult<List<PuActivityFilterGroupDto>> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject { put("puType", puType) }
            val res = gateway.invokeForAccount<PuActivityFilterListResultDto>(
                accountId = accountId,
                method = "activity.filters",
                payload = payload,
                device = account.device,
            )
            when (res) {
                is AppResult.Failure -> res
                is AppResult.Success -> {
                    categoryCache.recordFilterGroups(accountId, res.data.list)
                    AppResult.Success(res.data.list)
                }
            }
        }

    suspend fun getActivityDetail(accountId: String, activityId: Long): AppResult<PuActivityDetailDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject { put("activityId", activityId) }
            val res = gateway.invokeForAccount<PuActivityDetailDto>(accountId, "activity.get", payload, account.device)
            if (res is AppResult.Success) {
                val base = res.data.baseInfo
                val hasVisibleCategory = categoryCache.record(
                    accountId = accountId,
                    activityId = activityId,
                    info = PocketUniActivityCategoryInfo(
                        categoryId = base.categoryId,
                        categoryName = base.categoryName.trim(),
                        subCategoryId = base.subCategoryId,
                        levelName = base.levelName.trim(),
                    ),
                )
                if (!hasVisibleCategory) {
                    categoryCache.markProbedEmpty(accountId, activityId)
                }
            }
            res
        }

    /**
     * 针对列表/学分接口缺失 `categoryName` 的活动，并发受限地补全所属学分类别并写入共享缓存。
     * 命中缓存、已确认无分类或已在途拉取的活动直接跳过；遇到限流或未授权时立刻中止本轮剩余请求。
     */
    suspend fun enrichActivityCategories(
        accountId: String,
        activityIds: Collection<Long>,
        maxBatchSize: Int = MAX_ENRICH_BATCH_SIZE,
    ) {
        val snapshot = categoryCache.snapshotForAccount(accountId)
        val missingIds = activityIds
            .asSequence()
            .filter { id ->
                id > 0L &&
                    snapshot[id]?.displayLabel.isNullOrBlank() &&
                    !categoryCache.isProbedEmpty(accountId, id)
            }
            .distinct()
            .take(maxBatchSize.coerceAtLeast(1))
            .toList()
        if (missingIds.isEmpty()) return

        val semaphore = Semaphore(ENRICH_CONCURRENCY)
        val aborted = AtomicBoolean(false)
        coroutineScope {
            missingIds.forEach { id ->
                launch {
                    val flightKey = accountId to id
                    if (!inFlightEnrichKeys.add(flightKey)) return@launch
                    try {
                        semaphore.withPermit {
                            if (aborted.get()) return@withPermit
                            when (val res = getActivityDetail(accountId, id)) {
                                is AppResult.Success -> Unit
                                is AppResult.Failure -> {
                                    if (res.error is DomainError.RateLimited || res.error is DomainError.Unauthorized) {
                                        aborted.set(true)
                                    }
                                }
                            }
                        }
                    } finally {
                        inFlightEnrichKeys.remove(flightKey)
                    }
                }
            }
        }
    }

    suspend fun getJoinMaterials(accountId: String, activityId: Long): AppResult<List<PuJoinMaterialFieldDto>> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject { put("activityId", activityId) }
            val res = gateway.invokeForAccount<PuJoinMaterialListResultDto>(
                accountId = accountId,
                method = "activity.materials",
                payload = payload,
                device = account.device,
            )
            when (res) {
                is AppResult.Failure -> res
                is AppResult.Success -> AppResult.Success(res.data.list)
            }
        }

    /** 报名活动；如平台要求材料且未传入答案，返回 [PocketUniJoinOutcome.MaterialsRequired] 供界面渲染动态表单。 */
    suspend fun joinActivity(
        accountId: String,
        activityId: Long,
        answers: List<PuMaterialAnswerDto> = emptyList(),
    ): PocketUniJoinOutcome {
        val result = accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject {
                put("activityId", activityId)
                if (answers.isNotEmpty()) {
                    put("answers", gateway.json.encodeToJsonElement(answers))
                }
            }
            when (val raw = gateway.invokeAccountWithBridgeError(accountId, "activity.join", payload, account.device)) {
                is PuNativeCallResult.Success -> {
                    val op = gateway.decodePayload<PuOperationResultDto>(raw.data)
                    when (op) {
                        is AppResult.Failure -> op
                        is AppResult.Success -> AppResult.Success(
                            PocketUniJoinOutcome.Success(op.data.message),
                        )
                    }
                }
                is PuNativeCallResult.Failure -> {
                    if (raw.error.code == PocketUniNativeErrorCodec.CODE_MATERIALS_REQUIRED) {
                        val fields = raw.error.details?.get("fields")?.let { elem ->
                            runCatching {
                                gateway.json.decodeFromJsonElement<List<PuJoinMaterialFieldDto>>(elem)
                            }.getOrNull()
                        }.orEmpty()
                        AppResult.Success(PocketUniJoinOutcome.MaterialsRequired(fields))
                    } else {
                        AppResult.Failure(gateway.mapBridgeError(raw.error))
                    }
                }
            }
        }
        return when (result) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> PocketUniJoinOutcome.Failure(result.error)
        }
    }

    suspend fun cancelJoin(accountId: String, activityId: Long): AppResult<PuOperationResultDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject { put("activityId", activityId) }
            gateway.invokeForAccount(accountId, "activity.cancel", payload, account.device)
        }

    suspend fun cancelJoinApplication(
        accountId: String,
        activityId: Long,
        reason: String,
    ): AppResult<PuOperationResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("activityId", activityId)
            put("reason", reason.trim())
        }
        gateway.invokeForAccount(accountId, "activity.cancel_apply", payload, account.device)
    }

    suspend fun setCollected(accountId: String, activityId: Long, collect: Boolean): AppResult<PuOperationResultDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject { put("activityId", activityId) }
            val method = if (collect) "activity.collect" else "activity.uncollect"
            gateway.invokeForAccount(accountId, method, payload, account.device)
        }

    suspend fun listMyActivities(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuMyActivityListResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.my", payload, account.device)
    }

    suspend fun listCollectedActivities(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityListResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.collected", payload, account.device)
    }

    suspend fun listSignInTodo(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityListResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.todo_sign_in", payload, account.device)
    }

    suspend fun listSignOutTodo(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityListResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.todo_sign_out", payload, account.device)
    }

    suspend fun listCanSignActivities(accountId: String): AppResult<List<PuActivityListItemDto>> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val res = gateway.invokeForAccount<PuActivityListWrapperDto>(
                accountId = accountId,
                method = "activity.can_sign",
                device = account.device,
            )
            when (res) {
                is AppResult.Failure -> res
                is AppResult.Success -> AppResult.Success(res.data.list)
            }
        }

    suspend fun listActivityNews(
        accountId: String,
        activityId: Long,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityNoticeListDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("activityId", activityId)
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.news", payload, account.device)
    }

    suspend fun listActivityMembers(
        accountId: String,
        activityId: Long,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityMemberListDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("activityId", activityId)
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.members", payload, account.device)
    }

    suspend fun listActivityEvaluates(
        accountId: String,
        activityId: Long,
        page: Int = 1,
        limit: Int = DEFAULT_PAGE_LIMIT,
    ): AppResult<PuActivityEvaluateListDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("activityId", activityId)
            put("page", page)
            put("limit", limit)
        }
        gateway.invokeForAccount(accountId, "activity.evaluates", payload, account.device)
    }

    suspend fun submitEvaluate(
        accountId: String,
        activityId: Long,
        star: Double,
        content: String,
    ): AppResult<PuOperationResultDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = gateway.json.encodeToJsonElement(
            PuActivityEvaluateRequestDto(
                activityId = activityId,
                star = star,
                content = content.trim(),
            ),
        )
        gateway.invokeForAccount(accountId, "activity.submit_evaluate", payload, account.device)
    }

    companion object {
        const val DEFAULT_PAGE_LIMIT = 20
        private const val ENRICH_CONCURRENCY = 4
        private const val MAX_ENRICH_BATCH_SIZE = 60
    }
}
