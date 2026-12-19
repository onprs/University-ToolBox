package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCookie
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxSession
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 刷课专用会话组装与隔离缓存器：
 * - 从 [ChaoxingAccountSessionProvider] 只读导出目标账号 Cookie 快照并附加桌面端 User-Agent；
 * - Go 内核轮换返回的 `updated_session` 仅保存在刷课运行期内存中，绝不反向污染签到所用的移动设备桶；
 * - 会话失效时复用 [ChaoxingAccountSessionProvider.repairSessionIfPossible] 自动静默重登续期一次。
 */
@Singleton
class StudySessionAssembler @Inject constructor(private val sessionProvider: ChaoxingAccountSessionProvider) {
    private val runtimeSessions = ConcurrentHashMap<String, CxSession>()

    suspend fun getOrBuildSession(accountId: String): AppResult<CxSession> {
        runtimeSessions[accountId]?.let { cached ->
            if (cached.cookies.isNotEmpty()) return AppResult.Success(cached)
        }
        return loadFreshFromProvider(accountId)
    }

    fun recordUpdatedSession(accountId: String, updated: CxSession?) {
        if (updated != null && updated.cookies.isNotEmpty()) {
            runtimeSessions[accountId] = updated
        }
    }

    suspend fun repairAndReloadSession(accountId: String): AppResult<CxSession> {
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

    private suspend fun loadFreshFromProvider(accountId: String): AppResult<CxSession> {
        val cookies = sessionProvider.exportSessionCookies(accountId)
        if (cookies.isEmpty()) {
            return AppResult.Failure(DomainError.Unauthorized("该账号暂无有效登录态，请先重新登录"))
        }
        val session = CxSession(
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
        runtimeSessions[accountId] = session
        return AppResult.Success(session)
    }
}
