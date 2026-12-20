package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 活动所属学分类别元信息，用于在活动列表、我的活动、详情及学分明细间共享。
 */
data class PocketUniActivityCategoryInfo(
    val categoryId: Long = 0L,
    val categoryName: String = "",
    val subCategoryId: Long = 0L,
    val subCategoryName: String = "",
    val levelName: String = "",
) {
    /** 展示给用户的学分类别文案（含二级分类时拼接展示）。 */
    val displayLabel: String
        get() = when {
            categoryName.isNotBlank() &&
                subCategoryName.isNotBlank() &&
                subCategoryName != categoryName -> "$categoryName · $subCategoryName"
            categoryName.isNotBlank() -> categoryName
            subCategoryName.isNotBlank() -> subCategoryName
            else -> ""
        }

    /** 合并已有缓存与新信息：仅在同一主分类下保留既有二级分类，跨分类变更时清空旧二级分类。 */
    fun mergeWith(incoming: PocketUniActivityCategoryInfo): PocketUniActivityCategoryInfo {
        val categoryChanged = (incoming.categoryId > 0L && categoryId > 0L && incoming.categoryId != categoryId) ||
            (
                incoming.categoryName.isNotBlank() &&
                    categoryName.isNotBlank() &&
                    incoming.categoryName != categoryName
                )
        val nextCategoryId = incoming.categoryId.takeIf { it > 0L } ?: if (categoryChanged) 0L else categoryId
        val nextCategoryName = incoming.categoryName.ifBlank { categoryName }
        val nextSubId = incoming.subCategoryId.takeIf { it > 0L } ?: if (categoryChanged) 0L else subCategoryId
        val nextSubName = incoming.subCategoryName.ifBlank { if (categoryChanged) "" else subCategoryName }
        val nextLevel = incoming.levelName.ifBlank { levelName }
        return PocketUniActivityCategoryInfo(
            categoryId = nextCategoryId,
            categoryName = nextCategoryName,
            subCategoryId = nextSubId,
            subCategoryName = nextSubName,
            levelName = nextLevel,
        )
    }
}

/**
 * 按账号隔离的活动学分类别内存缓存。
 * 支持来自详情接口、按类别筛选结果和单类别学分筛选结果的统一写入与响应式订阅。
 */
@Singleton
class PocketUniActivityCategoryCache @Inject constructor() {
    private val flows = ConcurrentHashMap<String, MutableStateFlow<Map<Long, PocketUniActivityCategoryInfo>>>()
    private val subCategoryNamesByAccount = ConcurrentHashMap<String, Map<Long, String>>()
    private val categoryOrderByAccount = ConcurrentHashMap<String, List<String>>()
    private val probedEmptyByAccount = ConcurrentHashMap<String, MutableSet<Long>>()

    fun observeForAccount(accountId: String): Flow<Map<Long, PocketUniActivityCategoryInfo>> =
        flowFor(accountId).asStateFlow()

    fun snapshotForAccount(accountId: String): Map<Long, PocketUniActivityCategoryInfo> = flowFor(accountId).value

    fun getCategoryOrder(accountId: String): List<String> = categoryOrderByAccount[accountId].orEmpty()

    fun resolveSubCategoryName(accountId: String, subCategoryId: Long): String {
        if (subCategoryId <= 0L) return ""
        return subCategoryNamesByAccount[accountId]?.get(subCategoryId).orEmpty()
    }

    fun markProbedEmpty(accountId: String, activityId: Long) {
        if (activityId <= 0L) return
        val set = probedEmptyByAccount.computeIfAbsent(accountId) { ConcurrentHashMap.newKeySet() }
        if (set.size >= MAX_CACHED_ACTIVITIES_PER_ACCOUNT) {
            set.clear()
        }
        set.add(activityId)
    }

    fun isProbedEmpty(accountId: String, activityId: Long): Boolean =
        probedEmptyByAccount[accountId]?.contains(activityId) == true

    fun recordFilterGroups(accountId: String, groups: List<PuActivityFilterGroupDto>) {
        val categoryGroup = groups.firstOrNull { it.key == CATEGORY_FILTER_KEY }
        val order = categoryGroup?.infoList
            ?.filter { it.effectiveIdForGroup(CATEGORY_FILTER_KEY) > 0L && it.name.isNotBlank() }
            ?.map { it.name.trim() }
            ?.distinct()
            .orEmpty()
        if (order.isNotEmpty()) {
            categoryOrderByAccount[accountId] = order
        }
        val subMap = collectSubCategoryNames(groups)
        if (subMap.isNotEmpty()) {
            subCategoryNamesByAccount[accountId] = subMap
            backfillSubCategoryNames(accountId, subMap)
        }
    }

    /**
     * 记录单个活动的分类信息；先尝试解析二级分类名称再判定是否具备可见标签。
     * @return 是否已写入可供界面展示的非空分类标签；若仅记录了待回填的 `subCategoryId` 则返回 `false`。
     */
    fun record(accountId: String, activityId: Long, info: PocketUniActivityCategoryInfo): Boolean {
        if (activityId <= 0L) return false
        val normalized = normalizeWithSubName(accountId, info)
        val hasVisibleLabel = normalized.displayLabel.isNotBlank()
        if (!hasVisibleLabel && normalized.subCategoryId <= 0L) return false
        if (hasVisibleLabel) {
            probedEmptyByAccount[accountId]?.remove(activityId)
        }
        flowFor(accountId).update { current ->
            val merged = current[activityId]?.mergeWith(normalized) ?: normalized
            if (current[activityId] == merged) return@update current
            trimToLimit(current + (activityId to merged))
        }
        return hasVisibleLabel
    }

    fun recordBatch(accountId: String, activityIds: Collection<Long>, info: PocketUniActivityCategoryInfo) {
        if (activityIds.isEmpty()) return
        val normalized = normalizeWithSubName(accountId, info)
        if (normalized.displayLabel.isBlank()) return
        val probed = probedEmptyByAccount[accountId]
        flowFor(accountId).update { current ->
            val mutable = LinkedHashMap(current)
            var changed = false
            activityIds.forEach { id ->
                if (id > 0L) {
                    probed?.remove(id)
                    val existing = mutable[id]
                    val merged = existing?.mergeWith(normalized) ?: normalized
                    if (existing != merged) {
                        mutable[id] = merged
                        changed = true
                    }
                }
            }
            if (!changed) return@update current
            trimToLimit(mutable)
        }
    }

    /** 弱兜底批量写入：仅填充尚无可见分类标签的活动，不覆盖已有来自详情或精确筛选的分类。 */
    fun recordBatchIfAbsent(accountId: String, activityIds: Collection<Long>, info: PocketUniActivityCategoryInfo) {
        if (activityIds.isEmpty()) return
        val normalized = normalizeWithSubName(accountId, info)
        if (normalized.displayLabel.isBlank()) return
        val probed = probedEmptyByAccount[accountId]
        flowFor(accountId).update { current ->
            val mutable = LinkedHashMap(current)
            var changed = false
            activityIds.forEach { id ->
                if (id > 0L && mutable[id]?.displayLabel.isNullOrBlank()) {
                    probed?.remove(id)
                    val existing = mutable[id]
                    val merged = existing?.mergeWith(normalized) ?: normalized
                    if (existing != merged) {
                        mutable[id] = merged
                        changed = true
                    }
                }
            }
            if (!changed) return@update current
            trimToLimit(mutable)
        }
    }

    fun clearAccount(accountId: String) {
        flows.remove(accountId)
        subCategoryNamesByAccount.remove(accountId)
        categoryOrderByAccount.remove(accountId)
        probedEmptyByAccount.remove(accountId)
    }

    private fun collectSubCategoryNames(groups: List<PuActivityFilterGroupDto>): Map<Long, String> = buildMap {
        groups.firstOrNull { it.key == CATEGORY_FILTER_KEY }?.infoList?.forEach { parent ->
            parent.infoList.forEach { child ->
                val childId = child.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY)
                if (childId > 0L && child.name.isNotBlank()) {
                    put(childId, child.name.trim())
                }
            }
        }
        groups.firstOrNull { it.key == SUB_CATEGORY_FILTER_KEY }?.infoList?.forEach { opt ->
            val optId = opt.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY)
            if (optId > 0L && opt.name.isNotBlank()) {
                putIfAbsent(optId, opt.name.trim())
            }
        }
    }

    private fun backfillSubCategoryNames(accountId: String, subMap: Map<Long, String>) {
        val existingFlow = flows[accountId] ?: return
        val probed = probedEmptyByAccount[accountId]
        existingFlow.update { current ->
            if (current.isEmpty()) return@update current
            val mutable = LinkedHashMap(current)
            var changed = false
            current.forEach { (id, info) ->
                if (info.subCategoryId > 0L && info.subCategoryName.isBlank()) {
                    val resolved = subMap[info.subCategoryId].orEmpty()
                    if (resolved.isNotBlank()) {
                        mutable[id] = info.copy(subCategoryName = resolved)
                        probed?.remove(id)
                        changed = true
                    }
                }
            }
            if (changed) mutable else current
        }
    }

    private fun flowFor(accountId: String): MutableStateFlow<Map<Long, PocketUniActivityCategoryInfo>> =
        flows.computeIfAbsent(accountId) { MutableStateFlow(emptyMap()) }

    private fun normalizeWithSubName(
        accountId: String,
        info: PocketUniActivityCategoryInfo,
    ): PocketUniActivityCategoryInfo {
        val resolvedSub = info.subCategoryName.ifBlank { resolveSubCategoryName(accountId, info.subCategoryId) }
        return if (resolvedSub == info.subCategoryName) info else info.copy(subCategoryName = resolvedSub)
    }

    private fun trimToLimit(map: Map<Long, PocketUniActivityCategoryInfo>): Map<Long, PocketUniActivityCategoryInfo> {
        if (map.size <= MAX_CACHED_ACTIVITIES_PER_ACCOUNT) return map
        val excess = map.size - MAX_CACHED_ACTIVITIES_PER_ACCOUNT
        val trimmed = LinkedHashMap<Long, PocketUniActivityCategoryInfo>(MAX_CACHED_ACTIVITIES_PER_ACCOUNT)
        map.entries.drop(excess).forEach { (k, v) -> trimmed[k] = v }
        return trimmed
    }

    private companion object {
        const val CATEGORY_FILTER_KEY = "categorys"
        const val SUB_CATEGORY_FILTER_KEY = "subCategoryId"
        const val MAX_CACHED_ACTIVITIES_PER_ACCOUNT = 600
    }
}
