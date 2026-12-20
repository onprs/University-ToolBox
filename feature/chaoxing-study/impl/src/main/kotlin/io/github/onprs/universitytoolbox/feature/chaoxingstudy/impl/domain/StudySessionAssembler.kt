package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSessionCookie
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCookie
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxSession
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** 带显式代际号的刷课运行期会话租约，防止在途旧请求返回的 updatedSession 覆写重登后的新会话。 */
data class StudySessionLease(val session: CxSession, val generation: Long)

/**
 * 刷课专用会话组装与隔离缓存器：
 * - 从 [ChaoxingAccountSessionProvider] 只读导出目标账号 Cookie 快照并附加桌面端 User-Agent；
 * - 校验导出 Cookie 中的 UID 与目标账号一致，杜绝跨账号会话串扰；
 * - 检测基础 Cookie 指纹变化（如在账号管理重新登录），自动丢弃旧运行期缓存并阻止旧在途请求回写覆写；
 * - Go 内核轮换返回的 `updated_session` 仅保存在刷课运行期内存中，绝不反向污染签到所用的移动设备桶。
 */
@Singleton
class StudySessionAssembler @Inject constructor(private val sessionProvider: ChaoxingAccountSessionProvider) {
    private data class CachedSession(
        val sourceFingerprint: String,
        val allowedUids: Set<String>,
        val generation: Long,
        val session: CxSession,
    )

    private val runtimeSessions = ConcurrentHashMap<String, CachedSession>()
    private val generationSeq = AtomicLong(0L)

    suspend fun getOrBuildSession(accountId: String): AppResult<CxSession> =
        when (val lease = acquireSessionLease(accountId)) {
            is AppResult.Success -> AppResult.Success(lease.data.session)
            is AppResult.Failure -> lease
        }

    suspend fun acquireSessionLease(accountId: String): AppResult<StudySessionLease> {
        val account = sessionProvider.getAccount(accountId)
        val allowedUids = resolveAllowedUids(accountId, account?.uid)
        val exported = sessionProvider.exportSessionCookies(accountId)
        if (exported.isEmpty()) {
            runtimeSessions.remove(accountId)
            return AppResult.Failure(DomainError.Unauthorized("该账号暂无有效登录态，请先重新登录"))
        }
        if (!isCookieUidConsistent(exported, allowedUids)) {
            runtimeSessions.remove(accountId)
            return repairAndReloadSessionLease(accountId)
        }
        val sourceFingerprint = computeFingerprint(exported)
        runtimeSessions[accountId]?.let { cached ->
            if (cached.sourceFingerprint == sourceFingerprint &&
                cached.allowedUids == allowedUids &&
                cached.session.cookies.isNotEmpty()
            ) {
                return AppResult.Success(StudySessionLease(cached.session, cached.generation))
            }
        }
        val session = buildSession(exported)
        val generation = generationSeq.incrementAndGet()
        runtimeSessions[accountId] = CachedSession(sourceFingerprint, allowedUids, generation, session)
        return AppResult.Success(StudySessionLease(session, generation))
    }

    /**
     * 严格 fail-closed 回写轮换会话：仅当 `originGeneration` 与当前活跃代际精确匹配且 UID 一致时接受更新。
     */
    fun recordUpdatedSession(accountId: String, updated: CxSession?, originGeneration: Long): Boolean {
        if (updated == null || updated.cookies.isEmpty() || originGeneration <= 0L) return false
        var accepted = false
        runtimeSessions.computeIfPresent(accountId) { _, existing ->
            val valid = existing.generation == originGeneration &&
                isCxCookieUidConsistent(updated.cookies, existing.allowedUids)
            if (valid) {
                accepted = true
                existing.copy(session = updated)
            } else {
                accepted = false
                existing
            }
        }
        return accepted
    }

    suspend fun repairAndReloadSession(accountId: String): AppResult<CxSession> =
        when (val lease = repairAndReloadSessionLease(accountId)) {
            is AppResult.Success -> AppResult.Success(lease.data.session)
            is AppResult.Failure -> lease
        }

    suspend fun repairAndReloadSessionLease(accountId: String): AppResult<StudySessionLease> {
        runtimeSessions.remove(accountId)
        val repaired = sessionProvider.repairSessionIfPossible(accountId)
        if (!repaired) {
            return AppResult.Failure(DomainError.Unauthorized("学习通登录会话已失效，请前往账号管理重新登录"))
        }
        return loadFreshFromProvider(accountId)
    }

    fun clearRuntimeSession(accountId: String) {
        runtimeSessions.remove(accountId)
    }

    private suspend fun loadFreshFromProvider(accountId: String): AppResult<StudySessionLease> {
        val allowedUids = resolveAllowedUids(accountId, sessionProvider.getAccount(accountId)?.uid)
        val cookies = sessionProvider.exportSessionCookies(accountId)
        if (cookies.isEmpty()) {
            return AppResult.Failure(DomainError.Unauthorized("该账号暂无有效登录态，请先重新登录"))
        }
        if (!isCookieUidConsistent(cookies, allowedUids)) {
            return AppResult.Failure(DomainError.Unauthorized("学习通登录身份校验不一致，请前往账号管理重新登录"))
        }
        val session = buildSession(cookies)
        val generation = generationSeq.incrementAndGet()
        runtimeSessions[accountId] = CachedSession(computeFingerprint(cookies), allowedUids, generation, session)
        return AppResult.Success(StudySessionLease(session, generation))
    }

    private fun buildSession(cookies: List<ChaoxingSessionCookie>): CxSession = CxSession(
        cookies = cookies.map { c ->
            CxCookie(
                name = c.name,
                value = c.value,
                domain = c.domain,
                path = c.path,
                secure = c.secure,
                httpOnly = c.httpOnly,
                expires = c.expiresEpochSec,
            )
        },
        userAgent = CxSession.DEFAULT_DESKTOP_USER_AGENT,
        authorizedByUser = true,
    )

    private fun computeFingerprint(cookies: List<ChaoxingSessionCookie>): String = cookies
        .asSequence()
        .filter { it.name.lowercase(Locale.ROOT) in FINGERPRINT_COOKIE_NAMES_LOWER }
        .sortedWith(compareBy({ it.name.lowercase(Locale.ROOT) }, { it.domain.lowercase(Locale.ROOT) }, { it.path }))
        .joinToString(separator = "|") { "${it.name.lowercase(Locale.ROOT)}=${it.value}" }

    private fun resolveAllowedUids(accountId: String, accountUid: String?): Set<String> = buildSet {
        accountUid?.trim()?.takeIf(::isPositiveNumericUid)?.let(::add)
        if (accountId.startsWith(CANONICAL_ACCOUNT_PREFIX)) {
            accountId.removePrefix(CANONICAL_ACCOUNT_PREFIX)
                .trim()
                .takeIf(::isPositiveNumericUid)
                ?.let(::add)
        }
    }

    private fun isCookieUidConsistent(cookies: List<ChaoxingSessionCookie>, allowedUids: Set<String>): Boolean {
        if (allowedUids.isEmpty()) return true
        val cookieUids = cookies
            .filter { it.name.lowercase(Locale.ROOT) in UID_COOKIE_NAMES_LOWER }
            .map { it.value.trim() }
            .filter(::isPositiveNumericUid)
            .toSet()
        return cookieUids.isEmpty() || cookieUids.all { it in allowedUids }
    }

    private fun isCxCookieUidConsistent(cookies: List<CxCookie>, allowedUids: Set<String>): Boolean {
        if (allowedUids.isEmpty()) return true
        val cookieUids = cookies
            .filter { it.name.lowercase(Locale.ROOT) in UID_COOKIE_NAMES_LOWER }
            .map { it.value.trim() }
            .filter(::isPositiveNumericUid)
            .toSet()
        return cookieUids.isEmpty() || cookieUids.all { it in allowedUids }
    }

    private fun isPositiveNumericUid(value: String): Boolean =
        value.isNotEmpty() && value.all { it.isDigit() } && value != "0"

    private companion object {
        const val CANONICAL_ACCOUNT_PREFIX = "cx_"
        val UID_COOKIE_NAMES_LOWER = setOf("uid", "_uid")
        val FINGERPRINT_COOKIE_NAMES_LOWER = setOf("uid", "_uid", "_d", "vc3", "uf")
    }
}
