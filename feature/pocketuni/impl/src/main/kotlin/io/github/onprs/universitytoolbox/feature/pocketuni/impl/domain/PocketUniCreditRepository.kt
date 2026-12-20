package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditActivityHistoryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditApplyHistoryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditModulesDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditOverviewDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuUserHomeStatsDto
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 第二课堂学分总览、模块构成及活动/成果学分明细仓储。
 */
@Singleton
class PocketUniCreditRepository @Inject constructor(
    private val gateway: PocketUniNativeGateway,
    private val accountRepository: PocketUniAccountRepository,
) {
    suspend fun getHomeStats(accountId: String): AppResult<PuUserHomeStatsDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            gateway.invokeForAccount(accountId, "user.home_stats", device = account.device)
        }

    suspend fun getCreditOverview(accountId: String, puType: Int = 0, year: Int = 0): AppResult<PuCreditOverviewDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject {
                put("puType", puType)
                if (year > 0) put("year", year)
            }
            gateway.invokeForAccount(accountId, "credit.overview", payload, account.device)
        }

    suspend fun getActivityModules(accountId: String, puType: Int = 0, year: Int = 0): AppResult<PuCreditModulesDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject {
                put("puType", puType)
                if (year > 0) put("year", year)
            }
            gateway.invokeForAccount(accountId, "credit.activity_modules", payload, account.device)
        }

    suspend fun getApplyModules(accountId: String, puType: Int = 0, year: Int = 0): AppResult<PuCreditModulesDto> =
        accountRepository.executeAuthenticated(accountId) { account ->
            val payload = buildJsonObject {
                put("puType", puType)
                if (year > 0) put("year", year)
            }
            gateway.invokeForAccount(accountId, "credit.apply_modules", payload, account.device)
        }

    suspend fun listCreditActivities(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_CREDIT_PAGE_LIMIT,
        puType: Int = 0,
        year: Int = 0,
        moduleIds: List<Long> = emptyList(),
    ): AppResult<PuCreditActivityHistoryDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
            put("puType", puType)
            put("type", 1)
            if (year > 0) put("year", year)
            if (moduleIds.isNotEmpty()) {
                putJsonArray("ids") {
                    moduleIds.forEach { add(it) }
                }
            }
        }
        gateway.invokeForAccount(accountId, "credit.activities", payload, account.device)
    }

    suspend fun listCreditApplies(
        accountId: String,
        page: Int = 1,
        limit: Int = DEFAULT_CREDIT_PAGE_LIMIT,
        puType: Int = 0,
        year: Int = 0,
        moduleIds: List<Long> = emptyList(),
    ): AppResult<PuCreditApplyHistoryDto> = accountRepository.executeAuthenticated(accountId) { account ->
        val payload = buildJsonObject {
            put("page", page)
            put("limit", limit)
            put("puType", puType)
            put("type", 1)
            if (year > 0) put("year", year)
            if (moduleIds.isNotEmpty()) {
                putJsonArray("ids") {
                    moduleIds.forEach { add(it) }
                }
            }
        }
        gateway.invokeForAccount(accountId, "credit.applies", payload, account.device)
    }

    companion object {
        const val DEFAULT_CREDIT_PAGE_LIMIT = 20
    }
}
