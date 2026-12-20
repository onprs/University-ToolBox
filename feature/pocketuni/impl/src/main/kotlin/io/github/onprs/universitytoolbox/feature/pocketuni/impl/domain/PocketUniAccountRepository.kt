package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuClockOffsetResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuLoginRequestDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuLoginResultDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMobileLoginDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuNativeCallResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolListResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSessionDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuUserInfoDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * 账号登录结果，区分正常登录成功、需手机号核验引导与普通失败。
 */
sealed interface PocketUniLoginOutcome {
    data class Success(val account: PocketUniAccountEntity) : PocketUniLoginOutcome

    data class MobileVerificationRequired(
        val phone: String,
        val username: String,
        val schoolId: Long,
        val message: String,
    ) : PocketUniLoginOutcome

    data class Failure(val error: DomainError) : PocketUniLoginOutcome
}

/**
 * 第二课堂学校查询、多账号加密持久化、隔离引擎会话恢复与时钟校准仓储。
 */
@Singleton
class PocketUniAccountRepository @Inject constructor(
    private val gateway: PocketUniNativeGateway,
    private val accountDao: PocketUniAccountDao,
    private val grabTaskDao: PocketUniGrabTaskDao,
    private val grabEventDao: PocketUniGrabEventDao,
    private val cipher: PocketUniSecretCipher,
    private val accessGuard: PocketUniAccessGuard,
    private val timeProvider: TimeProvider,
    val categoryCache: PocketUniActivityCategoryCache = PocketUniActivityCategoryCache(),
) {
    private val schoolsMutex = Mutex()
    private val sessionLocks = ConcurrentHashMap<String, Mutex>()
    private val initializedSessions = ConcurrentHashMap.newKeySet<String>()
    private val credentialsLoadedSessions = ConcurrentHashMap.newKeySet<String>()
    private val creditNameCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var cachedSchools: List<PuSchoolDto> = emptyList()

    fun observeAccounts(): Flow<List<PocketUniAccountEntity>> = accountDao.observeAll()

    suspend fun getAccount(accountId: String): PocketUniAccountEntity? = accountDao.getById(accountId)

    /**
     * 获取当前账号所属学校自定义的学分单位名称（如「兑换学时」「学分」），内存缓存避免重复请求。
     * 若平台未返回或请求失败，返回空串由界面回退到默认「学分」。
     */
    suspend fun getCreditName(accountId: String): String {
        creditNameCache[accountId]?.let { return it }
        val res = executeAuthenticated(accountId) { account ->
            gateway.invokeForAccount<PuUserInfoDto>(accountId, "user.current", device = account.device)
        }
        return when (res) {
            is AppResult.Success -> {
                val unit = res.data.creditName.trim()
                creditNameCache[accountId] = unit
                unit
            }
            is AppResult.Failure -> ""
        }
    }

    /** 静默预热学校列表缓存，供用户输入搜索词后即时匹配。 */
    suspend fun prefetchSchools() {
        loadAllSchools(forceRefresh = false)
    }

    /** 按非空关键词匹配学校列表（空关键词直接返回空列表），按全称/简称精确度与前缀优先排序。 */
    suspend fun searchSchools(keyword: String, forceRefresh: Boolean = false): AppResult<List<PuSchoolDto>> {
        val needle = keyword.trim().lowercase()
        if (needle.isEmpty()) {
            return AppResult.Success(emptyList())
        }
        return when (val schools = loadAllSchools(forceRefresh)) {
            is AppResult.Failure -> schools
            is AppResult.Success -> {
                val filtered = schools.data
                    .filter { school ->
                        school.name.lowercase().contains(needle) || school.short.lowercase().contains(needle)
                    }
                    .sortedWith(
                        compareBy<PuSchoolDto> { schoolMatchRank(it, needle) }
                            .thenBy { it.name.length }
                            .thenBy { it.name },
                    )
                AppResult.Success(filtered)
            }
        }
    }

    /** 使用学校与学号/密码登录并加密落库，同时校准服务端时钟。 */
    suspend fun login(
        school: PuSchoolDto,
        username: String,
        password: String,
        device: String = PocketUniNativeGateway.DEFAULT_DEVICE,
    ): PocketUniLoginOutcome {
        accessGuard.requireAllowed()?.let { return PocketUniLoginOutcome.Failure(it) }
        val trimmedUser = username.trim()
        if (school.id <= 0L || trimmedUser.isEmpty() || password.isEmpty()) {
            return PocketUniLoginOutcome.Failure(
                DomainError.Validation(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_INVALID_LOGIN_INPUT, ""),
                ),
            )
        }

        val existing = accountDao.getBySchoolAndUsername(school.id, trimmedUser)
        if (existing == null) {
            val currentCount = accountDao.count()
            val quota = accessGuard.maxAllowedAccounts()
            if (currentCount >= quota) {
                return PocketUniLoginOutcome.Failure(
                    DomainError.Validation(
                        PocketUniNativeErrorCodec.encode(
                            PocketUniNativeErrorCodec.CODE_ACCOUNT_QUOTA_EXCEEDED,
                            quota.toString(),
                        ),
                    ),
                )
            }
        }

        val accountId = existing?.id ?: UUID.randomUUID().toString()
        val normalizedDevice = PocketUniNativeGateway.normalizeDevice(device)
        val reqPayload = gateway.json.encodeToJsonElement(
            PuLoginRequestDto(
                userName = trimmedUser,
                password = password,
                sid = school.id,
                device = normalizedDevice,
            ),
        )
        val res = gateway.invokeAccountWithBridgeError(accountId, "auth.login", reqPayload, normalizedDevice)
        val outcome = when (res) {
            is PuNativeCallResult.Failure -> mapLoginFailure(res.error, trimmedUser, school.id)
            is PuNativeCallResult.Success -> persistLoginResult(
                accountId = accountId,
                school = school,
                username = trimmedUser,
                password = password,
                device = normalizedDevice,
                data = res.data,
            )
        }
        if (existing == null && outcome !is PocketUniLoginOutcome.Success) {
            gateway.closeAccountEngine(accountId)
        }
        return outcome
    }

    /** 切换当前激活账号。 */
    suspend fun selectAccount(accountId: String) {
        accountDao.selectOnly(accountId)
    }

    /** 校准指定账号的平台服务端时钟偏移并持久化（支持 401 自动续期重试）。 */
    suspend fun calibrateClock(accountId: String): AppResult<Long> = executeAuthenticated(accountId) { account ->
        val res = gateway.invokeForAccount<PuClockOffsetResult>(
            accountId = accountId,
            method = "clock.calibrate",
            device = account.device,
        )
        when (res) {
            is AppResult.Failure -> res
            is AppResult.Success -> {
                accountDao.updateClockOffset(accountId, res.data.offsetMs, timeProvider.currentTimeMillis())
                AppResult.Success(res.data.offsetMs)
            }
        }
    }

    /** 退出登录并移除本地账号及关联的抢活动历史。 */
    suspend fun removeAccount(accountId: String, logoutRemote: Boolean = true): AppResult<Unit> {
        val account = accountDao.getById(accountId)
        if (logoutRemote && account != null) {
            runCatching {
                if (!initializedSessions.contains(accountId) && account.encryptedToken.isNotBlank()) {
                    restorePersistedToken(account)
                }
                gateway.invokeAccountRaw(accountId, "auth.logout", device = account.device)
            }
        }
        initializedSessions.remove(accountId)
        credentialsLoadedSessions.remove(accountId)
        creditNameCache.remove(accountId)
        categoryCache.clearAccount(accountId)
        gateway.closeAccountEngine(accountId)
        grabTaskDao.deleteByAccount(accountId)
        grabEventDao.pruneOrphans()
        accountDao.deleteById(accountId)
        val remaining = accountDao.getAll()
        if (remaining.isNotEmpty() && remaining.none { it.isSelected }) {
            accountDao.selectOnly(remaining.first().id)
        }
        return AppResult.Success(Unit)
    }

    /**
     * 确保目标账号的 Go 隔离引擎持有有效会话与时钟偏移；必要时自动从加密存储恢复或重新登录。
     *
     * @param requireAutoReloginCredentials 长时后台任务（如 `grab.run`）需为 true，确保 Go 侧持有登录凭据以启用 401 自动单飞重登。
     */
    suspend fun ensureSessionReady(
        accountId: String,
        forceRelogin: Boolean = false,
        requireAutoReloginCredentials: Boolean = false,
    ): PocketUniAccountEntity? {
        val lock = sessionLocks.computeIfAbsent(accountId) { Mutex() }
        return lock.withLock {
            val account = accountDao.getById(accountId) ?: return@withLock null
            val needsCredentials = requireAutoReloginCredentials && !credentialsLoadedSessions.contains(accountId)
            if (!forceRelogin && !needsCredentials && initializedSessions.contains(accountId)) {
                return@withLock account
            }
            val nowSec = timeProvider.currentEpochSeconds()
            val tokenValid = !forceRelogin &&
                !needsCredentials &&
                account.encryptedToken.isNotBlank() &&
                (account.tokenDeadline <= 0L || account.tokenDeadline > nowSec + TOKEN_EXPIRY_BUFFER_SEC)

            if (tokenValid) {
                val restored = restorePersistedToken(account)
                if (restored) {
                    applyStoredClockOffset(account)
                    initializedSessions.add(accountId)
                    return@withLock account
                }
            }
            reloginAccountLocked(account)
        }
    }

    /** 执行需要鉴权的账号操作，若命中会话失效则自动静默续期并重试一次。 */
    suspend fun <T> executeAuthenticated(
        accountId: String,
        block: suspend (account: PocketUniAccountEntity) -> AppResult<T>,
    ): AppResult<T> {
        val denied = accessGuard.requireAllowed()
        if (denied != null) return AppResult.Failure(denied)
        val account = ensureSessionReady(accountId)
            ?: return AppResult.Failure(
                DomainError.Unauthorized(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_LOGIN_REQUIRED, ""),
                ),
            )
        val first = block(account)
        return if (first is AppResult.Failure && isUnauthorizedError(first.error)) {
            val refreshed = ensureSessionReady(accountId, forceRelogin = true)
            if (refreshed != null) block(refreshed) else first
        } else {
            first
        }
    }

    private suspend fun loadAllSchools(forceRefresh: Boolean): AppResult<List<PuSchoolDto>> = schoolsMutex.withLock {
        if (!forceRefresh && cachedSchools.isNotEmpty()) {
            return@withLock AppResult.Success(cachedSchools)
        }
        when (val res = gateway.invokeAnonymous<PuSchoolListResult>("school.list")) {
            is AppResult.Failure -> res
            is AppResult.Success -> {
                cachedSchools = res.data.list
                AppResult.Success(cachedSchools)
            }
        }
    }

    private suspend fun persistLoginResult(
        accountId: String,
        school: PuSchoolDto,
        username: String,
        password: String,
        device: String,
        data: kotlinx.serialization.json.JsonElement,
    ): PocketUniLoginOutcome {
        val loginRes = when (val decoded = gateway.decodePayload<PuLoginResultDto>(data)) {
            is AppResult.Failure -> return PocketUniLoginOutcome.Failure(decoded.error)
            is AppResult.Success -> decoded.data
        }
        val userInfo = fetchLatestUserInfo(accountId, device, loginRes.baseUserInfo)
        val offsetMs = calibrateSilently(accountId, device)
        val encryptedPwd = runCatching { cipher.encryptPassword(accountId, password) }.getOrElse { err ->
            return PocketUniLoginOutcome.Failure(
                DomainError.Security(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_CREDENTIAL_ENCRYPT_FAILED, ""),
                    cause = err,
                ),
            )
        }
        val encryptedToken = runCatching { cipher.encryptToken(accountId, loginRes.token) }.getOrElse { err ->
            return PocketUniLoginOutcome.Failure(
                DomainError.Security(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_TOKEN_ENCRYPT_FAILED, ""),
                    cause = err,
                ),
            )
        }
        val entity = PocketUniAccountEntity(
            id = accountId,
            schoolId = loginRes.sid.takeIf { it > 0L } ?: school.id,
            schoolName = school.name,
            username = username,
            realName = userInfo.realname.ifBlank { userInfo.nickname.ifBlank { username } },
            collegeName = userInfo.collegeName,
            major = userInfo.major,
            className = userInfo.className,
            avatarUrl = userInfo.avatar.url,
            device = device,
            encryptedPassword = encryptedPwd,
            encryptedToken = encryptedToken,
            tokenDeadline = loginRes.deadline,
            clockOffsetMs = offsetMs,
            isSelected = true,
            updatedAtMs = timeProvider.currentTimeMillis(),
        )
        accountDao.upsertAndSelect(entity)
        initializedSessions.add(accountId)
        credentialsLoadedSessions.add(accountId)
        creditNameCache[accountId] = userInfo.creditName.trim()
        return PocketUniLoginOutcome.Success(entity)
    }

    private suspend fun fetchLatestUserInfo(
        accountId: String,
        device: String,
        fallback: PuUserInfoDto,
    ): PuUserInfoDto {
        val curr = gateway.invokeForAccount<PuUserInfoDto>(accountId, "user.current", device = device)
        return when (curr) {
            is AppResult.Success -> curr.data
            is AppResult.Failure -> fallback
        }
    }

    private suspend fun calibrateSilently(accountId: String, device: String): Long =
        when (val res = gateway.invokeForAccount<PuClockOffsetResult>(accountId, "clock.calibrate", device = device)) {
            is AppResult.Success -> res.data.offsetMs
            is AppResult.Failure -> 0L
        }

    private suspend fun restorePersistedToken(account: PocketUniAccountEntity): Boolean {
        val plainToken = runCatching { cipher.decryptToken(account.id, account.encryptedToken) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return false
        val normalizedDevice = PocketUniNativeGateway.normalizeDevice(account.device)
        val sessionPayload = gateway.json.encodeToJsonElement(
            PuSessionDto(
                token = plainToken,
                sid = account.schoolId,
                deadline = account.tokenDeadline,
                device = normalizedDevice,
            ),
        )
        val res = gateway.invokeAccountRaw(account.id, "session.set", sessionPayload, normalizedDevice)
        if (res is AppResult.Success && account.device != normalizedDevice) {
            accountDao.updateToken(
                accountId = account.id,
                encryptedToken = account.encryptedToken,
                deadline = account.tokenDeadline,
                updatedAtMs = timeProvider.currentTimeMillis(),
                device = normalizedDevice,
            )
        }
        return res is AppResult.Success
    }

    private suspend fun applyStoredClockOffset(account: PocketUniAccountEntity) {
        if (account.clockOffsetMs == 0L) return
        val payload = buildJsonObject { put("offset_ms", account.clockOffsetMs) }
        val normalizedDevice = PocketUniNativeGateway.normalizeDevice(account.device)
        gateway.invokeAccountRaw(account.id, "clock.set_offset", payload, normalizedDevice)
    }

    private suspend fun reloginAccountLocked(account: PocketUniAccountEntity): PocketUniAccountEntity? {
        val plainPassword = runCatching { cipher.decryptPassword(account.id, account.encryptedPassword) }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return null
        val normalizedDevice = PocketUniNativeGateway.normalizeDevice(account.device)
        val reqPayload = gateway.json.encodeToJsonElement(
            PuLoginRequestDto(
                userName = account.username,
                password = plainPassword,
                sid = account.schoolId,
                device = normalizedDevice,
            ),
        )
        val res = gateway.invokeForAccount<PuLoginResultDto>(account.id, "auth.login", reqPayload, normalizedDevice)
        if (res !is AppResult.Success) return null
        val encryptedToken = runCatching { cipher.encryptToken(account.id, res.data.token) }.getOrNull() ?: return null
        val nowMs = timeProvider.currentTimeMillis()
        accountDao.updateToken(account.id, encryptedToken, res.data.deadline, nowMs, device = normalizedDevice)
        applyStoredClockOffset(account)
        initializedSessions.add(account.id)
        credentialsLoadedSessions.add(account.id)
        if (res.data.baseUserInfo.creditName.isNotBlank()) {
            creditNameCache[account.id] = res.data.baseUserInfo.creditName.trim()
        }
        return account.copy(
            device = normalizedDevice,
            encryptedToken = encryptedToken,
            tokenDeadline = res.data.deadline,
            updatedAtMs = nowMs,
        )
    }

    private fun schoolMatchRank(school: PuSchoolDto, needle: String): Int {
        val name = school.name.lowercase()
        val short = school.short.lowercase()
        return when {
            name == needle || short == needle -> 0
            name.startsWith(needle) || short.startsWith(needle) -> 1
            else -> 2
        }
    }

    private fun mapLoginFailure(
        error: io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuBridgeError,
        username: String,
        schoolId: Long,
    ): PocketUniLoginOutcome {
        if (error.code == PocketUniNativeErrorCodec.CODE_MOBILE_VERIFICATION) {
            val mobileInfo = parseMobileVerificationDetails(error.details)
            return PocketUniLoginOutcome.MobileVerificationRequired(
                phone = mobileInfo?.phone.orEmpty(),
                username = mobileInfo?.username.orEmpty().ifBlank { username },
                schoolId = mobileInfo?.sid?.takeIf { it > 0L } ?: schoolId,
                message = error.message,
            )
        }
        return PocketUniLoginOutcome.Failure(gateway.mapBridgeError(error))
    }

    private fun parseMobileVerificationDetails(details: JsonObject?): PuMobileLoginDto? {
        val resultObj = details?.get("result") ?: return null
        return runCatching {
            gateway.json.decodeFromJsonElement<PuLoginResultDto>(resultObj).mobileLogin
        }.getOrNull()
    }

    private fun isUnauthorizedError(error: DomainError): Boolean {
        if (error !is DomainError.Unauthorized) return false
        val (code, _) = PocketUniNativeErrorCodec.decode(error.message)
        return code == PocketUniNativeErrorCodec.CODE_UNAUTHORIZED
    }

    private companion object {
        const val TOKEN_EXPIRY_BUFFER_SEC = 120L
    }
}
