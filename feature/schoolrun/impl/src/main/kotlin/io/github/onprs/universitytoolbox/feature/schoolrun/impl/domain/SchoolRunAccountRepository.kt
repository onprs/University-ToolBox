package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.result.flatMap
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountDao
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunSecretCipher
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolOptionDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunEndpointConfig
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * 模拟校园跑多账号与双后端登录仓储。
 * - v1 后端优先走 `whf -> pe` 双门登录，whf 失败自动回退仅走 pe；
 * - v2 与无 whf 地址的自定义后端直接走 pe 登录；
 * - 未指定学校时按学校列表自动定位账号所属学校；
 * - 当业务接口遇到 401/令牌过期时自动使用加密保存的凭据重新换取令牌并重试。
 */
@Singleton
class SchoolRunAccountRepository @Inject constructor(
    private val accountDao: SchoolRunAccountDao,
    private val apiClient: SchoolRunApiClient,
    private val secretCipher: SchoolRunSecretCipher,
    private val accessGuard: SchoolRunAccessGuard,
    private val timeProvider: TimeProvider,
) {
    fun observeAccounts(): Flow<List<SchoolRunAccountEntity>> = accountDao.observeAll()

    suspend fun getAccount(accountId: String): SchoolRunAccountEntity? = accountDao.findById(accountId)

    suspend fun getSelectedAccount(): SchoolRunAccountEntity? = accountDao.findSelected()

    suspend fun fetchSchools(endpoint: SchoolRunEndpointConfig): AppResult<List<SchoolOptionDto>> {
        val guardError = accessGuard.requireAllowed()
        val peBase = endpoint.normalizedPeBaseUrl
        return when {
            guardError != null -> AppResult.Failure(guardError)
            peBase.isBlank() -> AppResult.Failure(DomainError.Validation("请先填写有效的后端地址"))
            else -> apiClient.fetchSchoolOptions(peBase)
        }
    }

    suspend fun loginAndSave(
        endpoint: SchoolRunEndpointConfig,
        studentNo: String,
        password: String,
        selectedSchool: SchoolOptionDto? = null,
    ): AppResult<SchoolRunAccountEntity> {
        val cleanStudentNo = studentNo.trim()
        val cleanPassword = password.trim()
        val validationError = validateLoginInput(endpoint, cleanStudentNo, cleanPassword)
        if (validationError != null) return AppResult.Failure(validationError)

        val candidatesRes = resolveLoginCandidates(endpoint.normalizedPeBaseUrl, selectedSchool)
        val candidates = when (candidatesRes) {
            is AppResult.Failure -> return candidatesRes
            is AppResult.Success -> candidatesRes.data
        }
        return authenticateAcrossCandidates(endpoint, candidates, cleanStudentNo, cleanPassword).flatMap { auth ->
            persistAuthenticatedAccount(endpoint, cleanStudentNo, cleanPassword, auth)
        }
    }

    suspend fun refreshSession(accountId: String): AppResult<SchoolRunAccountEntity> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val account = accountDao.findById(accountId)
            ?: return AppResult.Failure(DomainError.Validation("账号不存在或已移除"))
        val plainPassword = runCatching {
            secretCipher.decryptPassword(account.id, account.encryptedPassword)
        }.getOrElse {
            return AppResult.Failure(DomainError.Unauthorized("本地加密凭据已失效，请重新登录"))
        }
        val school = SchoolOptionDto(account.schoolNumericId, account.schoolCode, account.schoolName)
        val endpoint = SchoolRunEndpointConfig(
            preset = SchoolRunBackendPreset.fromKey(account.backendPreset),
            peBaseUrl = account.peBaseUrl,
            whfBaseUrl = account.whfBaseUrl,
        )
        return authenticateAcrossCandidates(
            endpoint = endpoint,
            candidates = listOf(school),
            studentNo = account.studentNo,
            password = plainPassword,
        ).flatMap { auth ->
            updatePersistedSession(account, auth)
        }
    }

    suspend fun selectAccount(accountId: String) {
        accountDao.selectOnly(accountId)
    }

    suspend fun removeAccount(accountId: String) {
        val target = accountDao.findById(accountId) ?: return
        accountDao.deleteById(accountId)
        if (target.isSelected) {
            accountDao.getAll().firstOrNull()?.let { accountDao.selectOnly(it.id) }
        }
    }

    /**
     * 解密账号令牌并执行业务请求；若命中 401 令牌过期则自动重新登录刷新令牌并重试一次。
     */
    suspend fun <T> withValidSession(
        accountId: String,
        block: suspend (account: SchoolRunAccountEntity, campusToken: String) -> AppResult<T>,
    ): AppResult<T> {
        accessGuard.requireAllowed()?.let { return AppResult.Failure(it) }
        val account = accountDao.findById(accountId)
            ?: return AppResult.Failure(DomainError.Validation("请先添加并选择校园跑账号"))
        val token = decryptCampusTokenOrNull(account)
        if (!token.isNullOrBlank()) {
            val firstAttempt = block(account, token)
            if (firstAttempt !is AppResult.Failure || firstAttempt.error !is DomainError.Unauthorized) {
                return firstAttempt
            }
        }
        return retryWithRefreshedSession(account.id, block)
    }

    private suspend fun <T> retryWithRefreshedSession(
        accountId: String,
        block: suspend (account: SchoolRunAccountEntity, campusToken: String) -> AppResult<T>,
    ): AppResult<T> = refreshSession(accountId).flatMap { refreshed ->
        val newToken = decryptCampusTokenOrNull(refreshed)
        if (newToken.isNullOrBlank()) {
            AppResult.Failure(DomainError.Unauthorized("刷新令牌失败，请重新登录"))
        } else {
            block(refreshed, newToken)
        }
    }

    private fun decryptCampusTokenOrNull(account: SchoolRunAccountEntity): String? = runCatching {
        secretCipher.decryptToken(account.id, TOKEN_KIND_CAMPUS, account.encryptedCampusToken)
    }.getOrNull()

    private fun validateLoginInput(
        endpoint: SchoolRunEndpointConfig,
        studentNo: String,
        password: String,
    ): DomainError? = when {
        accessGuard.requireAllowed() != null -> accessGuard.requireAllowed()
        endpoint.normalizedPeBaseUrl.isBlank() -> DomainError.Validation("请填写有效的 PE 接口地址")
        studentNo.isEmpty() || password.isEmpty() -> DomainError.Validation("请输入学号和密码")
        else -> null
    }

    private suspend fun resolveLoginCandidates(
        peBaseUrl: String,
        selectedSchool: SchoolOptionDto?,
    ): AppResult<List<SchoolOptionDto>> {
        if (selectedSchool != null) {
            return AppResult.Success(listOf(selectedSchool))
        }
        return apiClient.fetchSchoolOptions(peBaseUrl).flatMap { schools ->
            if (schools.isEmpty()) {
                AppResult.Failure(DomainError.Network("服务端未返回可用学校列表"))
            } else {
                AppResult.Success(schools)
            }
        }
    }

    private suspend fun persistAuthenticatedAccount(
        endpoint: SchoolRunEndpointConfig,
        studentNo: String,
        password: String,
        auth: AuthenticatedSession,
    ): AppResult<SchoolRunAccountEntity> {
        val accountId = buildAccountId(studentNo, auth.school.schoolId, endpoint.backendIdentityKey)
        val existing = accountDao.findById(accountId)
        val quotaLimit = accessGuard.maxAllowedAccounts()
        if (existing == null && accountDao.count() >= quotaLimit) {
            return AppResult.Failure(
                DomainError.Unauthorized("已达到当前授权等级允许的最大账号数量上限（$quotaLimit 个）"),
            )
        }
        val nowMs = timeProvider.currentTimeMillis()
        val resolvedName = auth.displayName
            .ifBlank { existing?.displayName.orEmpty() }
            .ifBlank { studentNo }
        val entity = SchoolRunAccountEntity(
            id = accountId,
            studentNo = studentNo,
            displayName = resolvedName,
            schoolCode = auth.school.schoolId,
            schoolNumericId = auth.school.id,
            schoolName = auth.school.schoolName,
            backendPreset = endpoint.preset.key,
            peBaseUrl = endpoint.normalizedPeBaseUrl,
            whfBaseUrl = endpoint.normalizedWhfBaseUrl,
            peOnly = auth.peOnly,
            encryptedPassword = secretCipher.encryptPassword(accountId, password),
            encryptedCampusToken = secretCipher.encryptToken(accountId, TOKEN_KIND_CAMPUS, auth.campusToken),
            encryptedWhfToken = auth.whfToken?.let {
                secretCipher.encryptToken(accountId, TOKEN_KIND_WHF, it)
            },
            isSelected = true,
            lastLoginAtEpochMs = nowMs,
            createdAtEpochMs = existing?.createdAtEpochMs ?: nowMs,
        )
        accountDao.upsertAndSelect(entity)
        return AppResult.Success(entity)
    }

    private suspend fun updatePersistedSession(
        account: SchoolRunAccountEntity,
        auth: AuthenticatedSession,
    ): AppResult<SchoolRunAccountEntity> {
        val nowMs = timeProvider.currentTimeMillis()
        val updatedName = auth.displayName.ifBlank { account.displayName }
        val encryptedCampus = secretCipher.encryptToken(account.id, TOKEN_KIND_CAMPUS, auth.campusToken)
        val encryptedWhf = auth.whfToken?.let {
            secretCipher.encryptToken(account.id, TOKEN_KIND_WHF, it)
        }
        accountDao.updateSessionTokens(
            id = account.id,
            campusToken = encryptedCampus,
            whfToken = encryptedWhf,
            peOnly = auth.peOnly,
            displayName = updatedName,
            loginAtEpochMs = nowMs,
        )
        return AppResult.Success(
            account.copy(
                displayName = updatedName,
                peOnly = auth.peOnly,
                encryptedCampusToken = encryptedCampus,
                encryptedWhfToken = encryptedWhf,
                lastLoginAtEpochMs = nowMs,
            ),
        )
    }

    private data class AuthenticatedSession(
        val school: SchoolOptionDto,
        val campusToken: String,
        val whfToken: String?,
        val displayName: String,
        val peOnly: Boolean,
    )

    private suspend fun authenticateAcrossCandidates(
        endpoint: SchoolRunEndpointConfig,
        candidates: List<SchoolOptionDto>,
        studentNo: String,
        password: String,
    ): AppResult<AuthenticatedSession> {
        val peBase = endpoint.normalizedPeBaseUrl
        val whfBase = endpoint.normalizedWhfBaseUrl
        var lastError: DomainError? = null

        if (!whfBase.isNullOrBlank()) {
            when (val whfAttempt = tryWhfThenPe(whfBase, peBase, candidates, studentNo, password)) {
                is AppResult.Success -> return whfAttempt
                is AppResult.Failure -> lastError = whfAttempt.error
            }
        }
        return when (val peAttempt = tryPeOnly(peBase, candidates, studentNo, password)) {
            is AppResult.Success -> peAttempt
            is AppResult.Failure -> AppResult.Failure(lastError ?: peAttempt.error)
        }
    }

    private suspend fun tryWhfThenPe(
        whfBase: String,
        peBase: String,
        candidates: List<SchoolOptionDto>,
        studentNo: String,
        password: String,
    ): AppResult<AuthenticatedSession> {
        var lastError: DomainError? = null
        for (school in candidates) {
            when (val whfRes = apiClient.whfLogin(whfBase, school.schoolId, studentNo, password)) {
                is AppResult.Failure -> lastError = whfRes.error
                is AppResult.Success -> return apiClient.campusLogin(peBase, school.id, studentNo, password).flatMap {
                    AppResult.Success(
                        AuthenticatedSession(
                            school = school,
                            campusToken = it.token,
                            whfToken = whfRes.data.token,
                            displayName = whfRes.data.name,
                            peOnly = false,
                        ),
                    )
                }
            }
        }
        return AppResult.Failure(lastError ?: DomainError.Unauthorized("老平台认证失败"))
    }

    private suspend fun tryPeOnly(
        peBase: String,
        candidates: List<SchoolOptionDto>,
        studentNo: String,
        password: String,
    ): AppResult<AuthenticatedSession> {
        var lastError: DomainError? = null
        for (school in candidates) {
            when (val campusRes = apiClient.campusLogin(peBase, school.id, studentNo, password)) {
                is AppResult.Failure -> lastError = campusRes.error
                is AppResult.Success -> return AppResult.Success(
                    AuthenticatedSession(
                        school = school,
                        campusToken = campusRes.data.token,
                        whfToken = null,
                        displayName = "",
                        peOnly = true,
                    ),
                )
            }
        }
        return AppResult.Failure(lastError ?: DomainError.Unauthorized("账号或密码不正确，未能登录"))
    }

    companion object {
        const val TOKEN_KIND_CAMPUS = "campus"
        const val TOKEN_KIND_WHF = "whf"

        fun buildAccountId(studentNo: String, schoolCode: String, backendKey: String): String =
            "$studentNo@$schoolCode@$backendKey"
    }
}
