package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator

import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.feature.chaoxing.api.CHAOXING_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountDao
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAuditSink
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingSignRecordDao
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingSignRecordEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.NoOpChaoxingAuditSink
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActiveDetail
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSignType
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.device.ChaoxingDeviceIdentityHelper
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignAccountIdentity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignEnvironmentProbe
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionRequest
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * 单个账号在批量签到中的执行明细报告。
 */
data class AccountSignReport(
    val accountId: String,
    val maskedAccount: String,
    val displayName: String,
    val result: SignExecutionResult,
)

/**
 * 多账号协同签到汇总报告。
 */
data class BatchSignSummary(val activeId: Long, val reports: List<AccountSignReport>)

/** 单账号签到及其重试后的最终账号快照。 */
private data class RecoveryOutcome(
    val result: SignExecutionResult,
    val account: ChaoxingAccountEntity,
    val environment: SignEnvironmentProbe?,
)

/**
 * 多账号批量签到与风控限流协调器。
 * - 按 `LicenseCoordinator` 校验工具授权及子账号并发配额；
 * - 为每个账号携带独立或统一绑定的 `deviceCode` 与专属客户端 `User-Agent`；
 * - 全部账号统一使用各自活动详情下发的真实班级，避免缓存陈旧造成环境错配；
 * - 对同一课程活动按顺序注入随机抖动延迟并消耗令牌桶配额；
 * - 支持在会话过期时自动重登续期重试，并持久化详细本地签到审计记录。
 */
@Singleton
@Suppress("LongParameterList")
class MultiAccountSignCoordinator @Inject constructor(
    private val accountDao: ChaoxingAccountDao,
    private val signRecordDao: ChaoxingSignRecordDao,
    private val strategyDispatcher: SignStrategyDispatcher,
    private val rateLimitCoordinator: ChaoxingRateLimitCoordinator,
    private val licenseCoordinator: LicenseCoordinator,
    private val timeProvider: TimeProvider,
    private val auditSink: ChaoxingAuditSink = NoOpChaoxingAuditSink,
    private val sessionBridge: ChaoxingAccountSessionBridge = NoOpChaoxingAccountSessionBridge,
) {

    /**
     * 在打开二维码扫码器等前置阶段，后台并发为勾选账号预热活动详情与 `preSign` 上下文，
     * 避免动态二维码扫码后仍串行消耗额外网络往返导致 `enc` 过期。
     */
    suspend fun warmUpForAccounts(
        targetAccountIds: List<String>,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail? = null,
        prefetchedDetailAccountId: String? = null,
    ) {
        if (!licenseCoordinator.canAccess(CHAOXING_TOOL_ID, LicenseTier.STANDARD) || targetAccountIds.isEmpty()) {
            return
        }
        val allAccounts = accountDao.getAll().associateBy { it.accountId }
        val eligible = selectQuotaEligibleAccounts(targetAccountIds, allAccounts)
        coroutineScope {
            eligible.map { account ->
                async {
                    val readyAccount = ensureDeviceReady(account)
                    strategyDispatcher.warmUpEnvironment(
                        account = readyAccount.toIdentity(),
                        request = request,
                        prefetchedDetail = if (account.accountId == prefetchedDetailAccountId) {
                            prefetchedDetail
                        } else {
                            null
                        },
                    )
                }
            }.awaitAll()
        }
    }

    /**
     * 对指定账号集合执行签到或签退（单账号时 `targetAccountIds` 仅含一个 ID）。
     * 仅当 `accountId == prefetchedDetailAccountId` 时复用预取详情，避免把发起账号的班级套用到代签账号；
     * 动态刷新二维码场景自动跳过错峰延迟并并发提交，避免短周期 `enc` 在排队中过期。
     */
    suspend fun executeForAccounts(
        targetAccountIds: List<String>,
        courseName: String,
        activityTitle: String,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail? = null,
        prefetchedDetailAccountId: String? = null,
    ): BatchSignSummary {
        if (!licenseCoordinator.canAccess(CHAOXING_TOOL_ID, LicenseTier.STANDARD)) {
            val denial = SignExecutionResult.QuotaRestricted("当前授权未解锁学习通辅助功能")
            val deniedReports = targetAccountIds.map { id ->
                AccountSignReport(accountId = id, maskedAccount = id, displayName = "", result = denial)
            }
            return BatchSignSummary(activeId = request.activeId, reports = deniedReports)
        }

        val plans = buildExecutionPlans(targetAccountIds)
        val fastDynamicQrMode = prefetchedDetail?.dynamicQr == true
        val reports = if (fastDynamicQrMode && plans.size > 1) {
            executePlansConcurrently(
                plans = plans,
                courseName = courseName,
                activityTitle = activityTitle,
                request = request,
                prefetchedDetail = prefetchedDetail,
                prefetchedDetailAccountId = prefetchedDetailAccountId,
            )
        } else {
            executePlansSequentially(
                plans = plans,
                courseName = courseName,
                activityTitle = activityTitle,
                request = request,
                prefetchedDetail = prefetchedDetail,
                prefetchedDetailAccountId = prefetchedDetailAccountId,
                skipJitter = fastDynamicQrMode,
            )
        }

        val outcomeBrief = reports.joinToString(separator = "; ") { report ->
            val (code, msg) = report.result.toRecordSummary()
            val safeMsg = msg.replace('\n', ' ').replace('\r', ' ').take(AUDIT_MESSAGE_MAX_LEN)
            "$code($safeMsg)"
        }
        auditSink.recordSummary(
            action = "chaoxing_batch_sign",
            status = if (reports.any { it.result is SignExecutionResult.Success }) "SUCCESS" else "COMPLETED",
            summary = "活动 ${request.activeId} 共处理 ${reports.size} 个账号：$outcomeBrief",
        )
        return BatchSignSummary(activeId = request.activeId, reports = reports)
    }

    private sealed interface AccountExecutionPlan {
        data class Missing(val accountId: String) : AccountExecutionPlan

        data class QuotaDenied(val account: ChaoxingAccountEntity, val maxSubQuota: Int) : AccountExecutionPlan

        data class Ready(val account: ChaoxingAccountEntity) : AccountExecutionPlan
    }

    private suspend fun buildExecutionPlans(targetAccountIds: List<String>): List<AccountExecutionPlan> {
        val allAccounts = accountDao.getAll().associateBy { it.accountId }
        val maxSubQuota = licenseCoordinator.maxSubAccounts()
        var subAccountsUsed = 0
        return targetAccountIds.map { accountId ->
            val account = allAccounts[accountId]
            when {
                account == null -> AccountExecutionPlan.Missing(accountId)
                !account.isPrimary && subAccountsUsed >= maxSubQuota ->
                    AccountExecutionPlan.QuotaDenied(account, maxSubQuota)
                else -> {
                    if (!account.isPrimary) {
                        subAccountsUsed++
                    }
                    AccountExecutionPlan.Ready(account)
                }
            }
        }
    }

    private fun selectQuotaEligibleAccounts(
        targetAccountIds: List<String>,
        allAccounts: Map<String, ChaoxingAccountEntity>,
    ): List<ChaoxingAccountEntity> {
        val maxSubQuota = licenseCoordinator.maxSubAccounts()
        var subAccountsUsed = 0
        return buildList(targetAccountIds.size) {
            for (accountId in targetAccountIds) {
                val account = allAccounts[accountId]
                if (account != null && (account.isPrimary || subAccountsUsed < maxSubQuota)) {
                    if (!account.isPrimary) {
                        subAccountsUsed++
                    }
                    add(account)
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private suspend fun executePlansConcurrently(
        plans: List<AccountExecutionPlan>,
        courseName: String,
        activityTitle: String,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail?,
        prefetchedDetailAccountId: String?,
    ): List<AccountSignReport> = coroutineScope {
        plans.map { plan ->
            async {
                executeSinglePlan(
                    plan = plan,
                    courseName = courseName,
                    activityTitle = activityTitle,
                    request = request,
                    prefetchedDetail = prefetchedDetail,
                    prefetchedDetailAccountId = prefetchedDetailAccountId,
                )
            }
        }.awaitAll()
    }

    @Suppress("LongParameterList")
    private suspend fun executePlansSequentially(
        plans: List<AccountExecutionPlan>,
        courseName: String,
        activityTitle: String,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail?,
        prefetchedDetailAccountId: String?,
        skipJitter: Boolean,
    ): List<AccountSignReport> {
        val reports = ArrayList<AccountSignReport>(plans.size)
        plans.forEachIndexed { index, plan ->
            if (plan is AccountExecutionPlan.Ready && !skipJitter) {
                rateLimitCoordinator.awaitAccountTurn(index)
            }
            reports += executeSinglePlan(
                plan = plan,
                courseName = courseName,
                activityTitle = activityTitle,
                request = request,
                prefetchedDetail = prefetchedDetail,
                prefetchedDetailAccountId = prefetchedDetailAccountId,
            )
        }
        return reports
    }

    @Suppress("LongParameterList")
    private suspend fun executeSinglePlan(
        plan: AccountExecutionPlan,
        courseName: String,
        activityTitle: String,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail?,
        prefetchedDetailAccountId: String?,
    ): AccountSignReport = when (plan) {
        is AccountExecutionPlan.Missing -> AccountSignReport(
            accountId = plan.accountId,
            maskedAccount = plan.accountId,
            displayName = "",
            result = SignExecutionResult.Failed(DomainError.NotFound("账号不存在")),
        )

        is AccountExecutionPlan.QuotaDenied -> reportAndRecord(
            account = plan.account,
            courseName = courseName,
            activityTitle = activityTitle,
            request = request,
            result = SignExecutionResult.QuotaRestricted("超出当前授权子账号配额（上限 ${plan.maxSubQuota}）"),
        )

        is AccountExecutionPlan.Ready -> {
            val readyAccount = ensureDeviceReady(plan.account)
            val recovery = dispatchWithRecovery(
                account = readyAccount,
                request = request,
                prefetchedDetail = if (plan.account.accountId == prefetchedDetailAccountId) prefetchedDetail else null,
            )
            reportAndRecord(
                account = recovery.account,
                courseName = courseName,
                activityTitle = activityTitle,
                request = request,
                result = recovery.result,
                environmentProbe = recovery.environment,
            )
        }
    }

    private suspend fun dispatchWithRecovery(
        account: ChaoxingAccountEntity,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail?,
    ): RecoveryOutcome {
        var currentAccount = account
        var outcome = strategyDispatcher.dispatch(
            account = currentAccount.toIdentity(),
            request = request,
            prefetchedDetail = prefetchedDetail,
        )
        if (outcome.result is SignExecutionResult.SessionExpired &&
            sessionBridge.repairSessionIfPossible(account.accountId)
        ) {
            strategyDispatcher.clearWarmUp(account.accountId, request.activeId, request.courseId)
            // 重登可能刷新机构 fid，重试前重新读取账号，避免继续用旧机构提交。
            currentAccount = accountDao.getById(account.accountId) ?: currentAccount
            outcome = strategyDispatcher.dispatch(account = currentAccount.toIdentity(), request = request)
        }
        if (outcome.result is SignExecutionResult.DuplicateDeviceCode) {
            val isRegularAlreadySigned = outcome.environment?.detailSignType != ChaoxingSignType.SIGN_OUT.name &&
                strategyDispatcher.isAccountAlreadySigned(currentAccount.accountId, request.activeId)
            if (isRegularAlreadySigned) {
                outcome = outcome.copy(result = SignExecutionResult.AlreadySigned("您已签到过了"))
            } else if (!currentAccount.isPrimary) {
                val rotatedCode = rotateAccountDeviceCode(currentAccount)
                currentAccount = currentAccount.copy(deviceCode = rotatedCode, isUnifiedDeviceCode = false)
                outcome = strategyDispatcher.dispatch(account = currentAccount.toIdentity(), request = request)
            }
        }
        if (outcome.result is SignExecutionResult.SessionExpired) {
            accountDao.updateSessionStatus(
                accountId = account.accountId,
                sessionStatus = ChaoxingAccountManager.SESSION_EXPIRED,
                verifiedAtMs = timeProvider.currentTimeMillis(),
            )
        }
        return RecoveryOutcome(outcome.result, currentAccount, outcome.environment)
    }

    private suspend fun ensureDeviceReady(account: ChaoxingAccountEntity): ChaoxingAccountEntity {
        if (account.deviceCode.isNotBlank() &&
            account.clientUniqueId.isNotBlank() &&
            account.deviceModel.isNotBlank()
        ) {
            return account
        }
        val viaBridge = sessionBridge.ensureAccountDeviceIdentity(account)
        if (viaBridge.deviceCode.isNotBlank() &&
            viaBridge.clientUniqueId.isNotBlank() &&
            viaBridge.deviceModel.isNotBlank()
        ) {
            return viaBridge
        }
        val code = account.deviceCode.ifBlank { ChaoxingDeviceIdentityHelper.generateRandomDeviceCode() }
        val uniqueId = account.clientUniqueId.ifBlank { ChaoxingDeviceIdentityHelper.generateUniqueId() }
        val model = account.deviceModel.ifBlank { ChaoxingDeviceIdentityHelper.randomMainstreamDeviceModel() }
        val isUnified = account.deviceCode.isNotBlank() && account.isUnifiedDeviceCode
        accountDao.updateDeviceIdentity(
            accountId = account.accountId,
            deviceCode = code,
            isUnified = isUnified,
            uniqueId = uniqueId,
            deviceModel = model,
        )
        return account.copy(
            deviceCode = code,
            isUnifiedDeviceCode = isUnified,
            clientUniqueId = uniqueId,
            deviceModel = model,
        )
    }

    private suspend fun rotateAccountDeviceCode(account: ChaoxingAccountEntity): String {
        val viaBridge = sessionBridge.rotateRandomDeviceCode(account.accountId)
        if (viaBridge.isNotBlank()) {
            return viaBridge
        }
        val rotated = ChaoxingDeviceIdentityHelper.generateRandomDeviceCode()
        val uniqueId = account.clientUniqueId.ifBlank { ChaoxingDeviceIdentityHelper.generateUniqueId() }
        val model = account.deviceModel.ifBlank { ChaoxingDeviceIdentityHelper.randomMainstreamDeviceModel() }
        accountDao.updateDeviceIdentity(
            accountId = account.accountId,
            deviceCode = rotated,
            isUnified = false,
            uniqueId = uniqueId,
            deviceModel = model,
        )
        return rotated
    }

    private suspend fun reportAndRecord(
        account: ChaoxingAccountEntity,
        courseName: String,
        activityTitle: String,
        request: SignExecutionRequest,
        result: SignExecutionResult,
        environmentProbe: SignEnvironmentProbe? = null,
    ): AccountSignReport {
        val (outcomeCode, outcomeMessage) = result.toRecordSummary()
        signRecordDao.insert(
            ChaoxingSignRecordEntity(
                accountId = account.accountId,
                maskedAccount = account.maskedAccount,
                courseId = request.courseId,
                courseName = courseName,
                clazzId = environmentProbe?.appliedClazzId ?: request.clazzId,
                activeId = request.activeId,
                activityTitle = activityTitle,
                signType = environmentProbe?.detailSignType ?: resolveSignTypeLabel(request),
                outcome = outcomeCode,
                message = outcomeMessage,
                timestampMs = timeProvider.currentTimeMillis(),
                environmentSnapshot = formatEnvironmentSnapshot(account, environmentProbe),
            ),
        )
        return AccountSignReport(
            accountId = account.accountId,
            maskedAccount = account.maskedAccount,
            displayName = account.displayName,
            result = result,
        )
    }

    /** 组装可直接写入本地审计记录的环境快照，仅保存本地可读的标识字段。 */
    private fun formatEnvironmentSnapshot(account: ChaoxingAccountEntity, probe: SignEnvironmentProbe?): String? {
        if (probe == null) {
            return null
        }
        val userAgent = account.resolveClientUserAgent()
            ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT
        return listOf(
            "httpMethod=POST",
            "uid=${probe.accountUid}",
            "fid=${probe.accountFid}",
            "deviceCode=${account.deviceCode}",
            "isUnifiedDeviceCode=${account.isUnifiedDeviceCode}",
            "userAgent=$userAgent",
            "activeId=${probe.activeId}",
            "courseId=${probe.requestCourseId}",
            "requestedClazzId=${probe.requestedClazzId}",
            "detailClazzId=${probe.detailClazzId}",
            "appliedClazzId=${probe.appliedClazzId}",
            "usedPrefetchedDetail=${probe.usedPrefetchedDetail}",
            "usedWarmedPreSign=${probe.usedWarmedPreSign}",
            "signType=${probe.detailSignType}",
            "preSignActiveId=${probe.preSignActiveId ?: ""}",
            "preSignClassId=${probe.preSignClassId ?: ""}",
            "preSignCourseId=${probe.preSignCourseId ?: ""}",
            "preSignPuid=${probe.preSignPuid ?: ""}",
            "preSignFid=${probe.preSignFid.orEmpty()}",
            "preSignActiveStatus=${probe.preSignActiveStatus ?: ""}",
            "preSignAttendStatus=${probe.preSignAttendStatus ?: ""}",
            "preSignExpired=${probe.preSignExpired}",
            "preSignNoPermission=${probe.preSignNoPermission}",
            "preSignStatusHint=${probe.preSignStatusHint.orEmpty().replace('\n', ' ').replace('\r', ' ')}",
        ).joinToString(separator = "\n")
    }

    private fun ChaoxingAccountEntity.resolveClientUserAgent(): String? =
        if (clientUniqueId.isNotBlank() && deviceModel.isNotBlank()) {
            ChaoxingDeviceIdentityHelper.buildClientUserAgent(deviceModel, clientUniqueId)
        } else {
            null
        }

    private fun resolveSignTypeLabel(request: SignExecutionRequest): String = when {
        !request.enc.isNullOrBlank() || !request.rawQrContent.isNullOrBlank() -> "QR_CODE"
        request.photoBytes != null || !request.preUploadedObjectId.isNullOrBlank() -> "PHOTO"
        request.latitude != null && request.longitude != null -> "LOCATION"
        !request.signCode.isNullOrBlank() -> "CODE_OR_GESTURE"
        else -> "NORMAL"
    }

    private fun ChaoxingAccountEntity.toIdentity(): SignAccountIdentity = SignAccountIdentity(
        accountId = accountId,
        uid = uid,
        fid = fid,
        maskedAccount = maskedAccount,
        displayName = displayName,
        deviceCode = deviceCode,
        clientUserAgent = resolveClientUserAgent(),
    )

    private fun SignExecutionResult.toRecordSummary(): Pair<String, String> = when (this) {
        is SignExecutionResult.Success -> "SUCCESS" to message
        is SignExecutionResult.AlreadySigned -> "ALREADY_SIGNED" to message
        is SignExecutionResult.RequiresCaptcha -> "CAPTCHA_SUSPENDED" to message
        is SignExecutionResult.RequiresExtraInput -> "MISSING_INPUT" to message
        is SignExecutionResult.SessionExpired -> "SESSION_EXPIRED" to message
        is SignExecutionResult.QuotaRestricted -> "QUOTA_RESTRICTED" to message
        is SignExecutionResult.DuplicateDeviceCode -> "DUPLICATE_DEVICE" to message
        is SignExecutionResult.Rejected -> "REJECTED" to message
        is SignExecutionResult.Failed -> "FAILED" to error.message
    }

    companion object {
        private const val AUDIT_MESSAGE_MAX_LEN = 48
    }
}
