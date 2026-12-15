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
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.device.ChaoxingDeviceIdentityHelper
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignAccountIdentity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignEnvironmentProbe
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionRequest
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import javax.inject.Inject
import javax.inject.Singleton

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
     * 对指定账号集合执行签到或签退（单账号时 `targetAccountIds` 仅含一个 ID）。
     * 仅当 `accountId == prefetchedDetailAccountId` 时复用预取详情，避免把发起账号的班级套用到代签账号。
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

        val allAccounts = accountDao.getAll().associateBy { it.accountId }
        val maxSubQuota = licenseCoordinator.maxSubAccounts()
        var subAccountsUsed = 0
        val reports = ArrayList<AccountSignReport>(targetAccountIds.size)

        targetAccountIds.forEachIndexed { index, accountId ->
            val account = allAccounts[accountId]
            if (account == null) {
                reports += AccountSignReport(
                    accountId = accountId,
                    maskedAccount = accountId,
                    displayName = "",
                    result = SignExecutionResult.Failed(DomainError.NotFound("账号不存在")),
                )
                return@forEachIndexed
            }

            if (!account.isPrimary) {
                if (subAccountsUsed >= maxSubQuota) {
                    val restricted = SignExecutionResult.QuotaRestricted(
                        "超出当前授权子账号配额（上限 $maxSubQuota）",
                    )
                    reports += reportAndRecord(account, courseName, activityTitle, request, restricted)
                    return@forEachIndexed
                }
                subAccountsUsed++
            }

            rateLimitCoordinator.awaitAccountTurn(index)
            val readyAccount = ensureDeviceReady(account)
            val recovery = dispatchWithRecovery(
                account = readyAccount,
                request = request,
                prefetchedDetail = if (accountId == prefetchedDetailAccountId) prefetchedDetail else null,
            )
            reports += reportAndRecord(
                account = recovery.account,
                courseName = courseName,
                activityTitle = activityTitle,
                request = request,
                result = recovery.result,
                environmentProbe = recovery.environment,
            )
        }

        auditSink.recordSummary(
            action = "chaoxing_batch_sign",
            status = if (reports.any { it.result is SignExecutionResult.Success }) "SUCCESS" else "COMPLETED",
            summary = "活动 ${request.activeId} 共处理 ${reports.size} 个账号",
        )
        return BatchSignSummary(activeId = request.activeId, reports = reports)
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
            // 重登可能刷新机构 fid，重试前重新读取账号，避免继续用旧机构提交。
            currentAccount = accountDao.getById(account.accountId) ?: currentAccount
            outcome = strategyDispatcher.dispatch(account = currentAccount.toIdentity(), request = request)
        }
        if (outcome.result is SignExecutionResult.DuplicateDeviceCode && !currentAccount.isPrimary) {
            val rotatedCode = rotateAccountDeviceCode(currentAccount)
            currentAccount = currentAccount.copy(deviceCode = rotatedCode, isUnifiedDeviceCode = false)
            outcome = strategyDispatcher.dispatch(account = currentAccount.toIdentity(), request = request)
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
            "signType=${probe.detailSignType}",
            "preSignActiveId=${probe.preSignActiveId ?: ""}",
            "preSignClassId=${probe.preSignClassId ?: ""}",
            "preSignCourseId=${probe.preSignCourseId ?: ""}",
            "preSignPuid=${probe.preSignPuid ?: ""}",
            "preSignFid=${probe.preSignFid.orEmpty()}",
            "preSignActiveStatus=${probe.preSignActiveStatus ?: ""}",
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
}
