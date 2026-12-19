package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator

import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSessionCookie
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountDao
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * [ChaoxingAccountSessionProvider] 默认实现：复用意图隔离的 [AccountCookieVault] 与 [ChaoxingAccountManager]。
 */
@Singleton
class DefaultChaoxingAccountSessionProvider @Inject constructor(
    private val accountDao: ChaoxingAccountDao,
    private val cookieVault: AccountCookieVault,
    private val accountManager: ChaoxingAccountManager,
    private val timeProvider: TimeProvider,
) : ChaoxingAccountSessionProvider {

    override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = accountDao.observeAll().map { entities ->
        entities.map { it.toSharedAccount() }
    }

    override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? =
        accountDao.getById(accountId)?.toSharedAccount()

    override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> {
        val nowMs = timeProvider.currentTimeMillis()
        return cookieVault.getAllCookies(accountId)
            .filter { stored ->
                stored.expiresAt > nowMs &&
                    stored.name.isNotBlank() &&
                    stored.domain.isNotBlank()
            }
            .map { stored ->
                val expiresSec = if (stored.expiresAt >= OKHTTP_MAX_COOKIE_DATE_MS) {
                    0.0
                } else {
                    stored.expiresAt / MILLIS_PER_SECOND
                }
                ChaoxingSessionCookie(
                    name = stored.name,
                    value = stored.value,
                    domain = stored.domain,
                    path = stored.path.ifBlank { "/" },
                    secure = stored.secure,
                    httpOnly = stored.httpOnly,
                    expiresEpochSec = expiresSec,
                )
            }
    }

    override suspend fun repairSessionIfPossible(accountId: String): Boolean =
        accountManager.repairSessionIfPossible(accountId)

    private fun ChaoxingAccountEntity.toSharedAccount(): ChaoxingSharedAccount = ChaoxingSharedAccount(
        accountId = accountId,
        uid = uid,
        fid = fid,
        maskedAccount = maskedAccount,
        displayName = displayName,
        schoolName = schoolName,
        avatarUrl = avatarUrl,
        isPrimary = isPrimary,
        isEnabled = isEnabled,
        isSessionActive = sessionStatus == ChaoxingAccountManager.SESSION_ACTIVE,
    )

    companion object {
        private const val MILLIS_PER_SECOND = 1000.0
        private const val OKHTTP_MAX_COOKIE_DATE_MS = 253_402_300_799_000L
    }
}
