package io.github.onprs.universitytoolbox.feature.chaoxing.api

import kotlinx.coroutines.flow.Flow

/**
 * 供其他学习通关联工具只读消费的脱敏账号摘要，不含任何密码或原始 Cookie。
 */
data class ChaoxingSharedAccount(
    val accountId: String,
    val uid: String,
    val fid: String,
    val maskedAccount: String,
    val displayName: String,
    val schoolName: String,
    val avatarUrl: String,
    val isPrimary: Boolean,
    val isEnabled: Boolean,
    val isSessionActive: Boolean,
)

/**
 * 跨模块只读导出的单条会话 Cookie 快照。
 */
data class ChaoxingSessionCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    val expiresEpochSec: Double,
)

/**
 * 学习通账号池与会话快照共享契约：
 * - 由 `:feature:chaoxing:impl` 提供唯一绑定实现；
 * - 避免其他工具模块横向依赖 `:feature:chaoxing:impl`；
 * - 仅导出只读 Cookie 快照与受控续期能力，防止跨工具反向污染签到会话桶。
 */
interface ChaoxingAccountSessionProvider {
    fun observeAccounts(): Flow<List<ChaoxingSharedAccount>>

    suspend fun getAccount(accountId: String): ChaoxingSharedAccount?

    suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie>

    suspend fun repairSessionIfPossible(accountId: String): Boolean

    companion object {
        const val ACCOUNTS_DEEP_LINK = "universitytoolbox://chaoxing-accounts"
    }
}
