package io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.dispatcher.DefaultDispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseEngine
import io.github.onprs.universitytoolbox.core.license.api.LicenseEntitlement
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingCredentialCipher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingDatabase
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountContext
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountSessionInterceptor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.InMemoryAccountCookieStorage
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.AccountBindResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.ChaoxingAccountManager
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.MultiAccountSignCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.JitterStrategy
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.TokenBucketRateLimiter
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.CodeAndGestureSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.LocationSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.NormalSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.PhotoSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.QrCodeSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionRequest
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 基于独立沙箱测试班级的全链路实弹验证测试。
 * 仅在显式开启 `-Dchaoxing.liveSandbox=true` 且本机存在 `.env` 与 `.env.chaoxing-test` 时执行；
 * 常规 CI 与普通离线单测自动跳过，绝不触碰真实课堂数据。
 */
@RunWith(RobolectricTestRunner::class)
class ChaoxingSandboxSignIntegrationTest {
    @Before
    fun initOkHttp() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `live sandbox end to end sign protocols via ChaoxingAccountManager and MultiAccountSignCoordinator`() =
        runTest {
            val enabled = System.getenv("CHAOXING_LIVE_SANDBOX") == "true" ||
                System.getProperty("chaoxing.liveSandbox") == "true"
            assumeTrue(
                "未启用沙箱实弹测试（需设置 CHAOXING_LIVE_SANDBOX=true）",
                enabled,
            )
            val teacherEnv = loadEnvFile(".env")
            val studentEnv = loadEnvFile(".env.chaoxing-test")
            val teacherPhone = teacherEnv["CHAOXING_PHONE"].orEmpty().trim()
            val teacherPwd = teacherEnv["CHAOXING_PASSWORD"].orEmpty().trim()
            val bindUrl = studentEnv["CHAOXING_TEST_BIND_URL"].orEmpty().trim()
            val courseId = studentEnv["CHAOXING_TEST_COURSE_ID"]?.trim()?.toLongOrNull() ?: 0L
            val classId = studentEnv["CHAOXING_TEST_CLASS_ID"]?.trim()?.toLongOrNull() ?: 0L
            val hasAllConfigs = teacherPhone.isNotEmpty() &&
                teacherPwd.isNotEmpty() &&
                bindUrl.isNotEmpty() &&
                courseId > 0L &&
                classId > 0L
            assumeTrue(
                "缺少 .env 或 .env.chaoxing-test 沙箱配置，跳过实弹测试",
                hasAllConfigs,
            )

            val runtime = buildRuntime()
            try {
                val teacherAuth = runtime.authRemote.loginWithPassword(
                    provisionalAccountId = "sandbox_teacher",
                    accountInput = teacherPhone,
                    plainPassword = teacherPwd,
                ) as AppResult.Success
                val teacher = teacherAuth.data as ChaoxingLoginOutcome.Authenticated
                val studentBind = runtime.accountManager.importFromSharedText(bindUrl) as AccountBindResult.Bound
                val student = studentBind.account
                assertTrue("导入链接应保留统一设备码标记", student.isUnifiedDeviceCode)

                val ctx = SandboxContext(
                    runtime = runtime,
                    teacherAccountId = teacher.accountId,
                    teacherFid = teacher.profile.fid,
                    studentAccountId = student.accountId,
                    courseId = courseId,
                    classId = classId,
                )
                verifyNormalAndDuplicate(ctx)
                verifyPhotoSign(ctx)
                verifyDynamicQrSign(ctx)
                verifyLocationSign(ctx)
                verifyGestureAndCodeSigns(ctx)
            } finally {
                runtime.database.close()
            }
        }

    private suspend fun verifyNormalAndDuplicate(ctx: SandboxContext) {
        val activeId = ctx.createSign(title = "Kotlin沙箱-普通签到", otherId = 0)
        try {
            val req = SignExecutionRequest(courseId = ctx.courseId, clazzId = ctx.classId, activeId = activeId)
            val first = ctx.executeStudentSign("沙箱普通签到", req)
            assertTrue("普通签到应成功，实际: $first", first is SignExecutionResult.Success)
            val attend = ctx.runtime.remote.fetchSignAttendRecord(ctx.studentAccountId, activeId)
            assertTrue(attend is AppResult.Success && attend.data.userStatus.isSignedSuccess)

            val dup = ctx.executeStudentSign("沙箱普通签到", req)
            assertTrue("重复签到应判为 AlreadySigned，实际: $dup", dup is SignExecutionResult.AlreadySigned)
            val reloaded = ctx.runtime.database.accountDao().getById(ctx.studentAccountId)!!
            assertTrue("自身重复签到不得破坏统一设备码", reloaded.isUnifiedDeviceCode)
        } finally {
            ctx.endSign(activeId)
        }
    }

    private suspend fun verifyPhotoSign(ctx: SandboxContext) {
        val activeId = ctx.createSign(title = "Kotlin沙箱-拍照签到", otherId = 0, extra = mapOf("ifphoto" to "1"))
        try {
            val req = SignExecutionRequest(
                courseId = ctx.courseId,
                clazzId = ctx.classId,
                activeId = activeId,
                photoBytes = buildUniqueJpegBytes(),
                photoFileName = "sandbox_photo_${System.currentTimeMillis()}.jpg",
            )
            val res = ctx.executeStudentSign("沙箱拍照签到", req)
            assertTrue("拍照签到应成功，实际: $res", res is SignExecutionResult.Success)
            val attend = ctx.runtime.remote.fetchSignAttendRecord(ctx.studentAccountId, activeId)
            assertTrue(attend is AppResult.Success && attend.data.userStatus.isSignedSuccess)
        } finally {
            ctx.endSign(activeId)
        }
    }

    private suspend fun verifyDynamicQrSign(ctx: SandboxContext) {
        val activeId = ctx.createSign(
            title = "Kotlin沙箱-动态二维码",
            otherId = 2,
            extra = mapOf("ifrefreshewm" to "1", "signCode" to "Ab12Cd"),
        )
        try {
            val baseReq = SignExecutionRequest(courseId = ctx.courseId, clazzId = ctx.classId, activeId = activeId)
            ctx.runtime.coordinator.warmUpForAccounts(listOf(ctx.studentAccountId), baseReq)

            val badRes = ctx.executeStudentSign("沙箱动态二维码", baseReq.copy(enc = "EXPIRED_ENC_000"))
            assertTrue("无效 enc 应被拒签，实际: $badRes", badRes is SignExecutionResult.Rejected)

            val freshEnc = ctx.fetchTeacherQrEnc(activeId)
            val qrUrl = "https://mobilelearn.chaoxing.com/widget/sign/e" +
                "?id=$activeId&c=$activeId&enc=$freshEnc&DB_STRATEGY=PRIMARY_KEY&STRATEGY_PARA=id"
            val okRes = ctx.executeStudentSign("沙箱动态二维码", baseReq.copy(rawQrContent = qrUrl))
            assertTrue("动态二维码签到应成功，实际: $okRes", okRes is SignExecutionResult.Success)
        } finally {
            ctx.endSign(activeId)
        }
    }

    private suspend fun verifyLocationSign(ctx: SandboxContext) {
        val activeId = ctx.createSign(
            title = "Kotlin沙箱-位置签到",
            otherId = 4,
            extra = mapOf(
                "ifopenAddress" to "1",
                "locationText" to "沙箱测试定位点",
                "locationLatitude" to TARGET_LAT_STR,
                "locationLongitude" to TARGET_LNG_STR,
                "locationRange" to "100",
            ),
        )
        try {
            val farReq = SignExecutionRequest(
                courseId = ctx.courseId,
                clazzId = ctx.classId,
                activeId = activeId,
                latitude = OUT_OF_RANGE_LAT,
                longitude = OUT_OF_RANGE_LNG,
                address = "远端坐标",
            )
            val farRes = ctx.executeStudentSign("沙箱位置签到", farReq)
            assertTrue("超范围坐标应被拒签，实际: $farRes", farRes is SignExecutionResult.Rejected)

            val inReq = farReq.copy(latitude = TARGET_LAT, longitude = TARGET_LNG, address = "沙箱测试定位点")
            val okRes = ctx.executeStudentSign("沙箱位置签到", inReq)
            assertTrue("范围内位置签到应成功，实际: $okRes", okRes is SignExecutionResult.Success)
        } finally {
            ctx.endSign(activeId)
        }
    }

    private suspend fun verifyGestureAndCodeSigns(ctx: SandboxContext) {
        val gestureId = ctx.createSign(title = "Kotlin沙箱-手势签到", otherId = 3, extra = mapOf("signCode" to "1235789"))
        try {
            val badGesture = ctx.executeStudentSign(
                "沙箱手势签到",
                SignExecutionRequest(
                    courseId = ctx.courseId,
                    clazzId = ctx.classId,
                    activeId = gestureId,
                    signCode = "147",
                ),
            )
            assertTrue(badGesture is SignExecutionResult.Rejected && badGesture.message.contains("还剩"))
            val okGesture = ctx.executeStudentSign(
                "沙箱手势签到",
                SignExecutionRequest(
                    courseId = ctx.courseId,
                    clazzId = ctx.classId,
                    activeId = gestureId,
                    signCode = "1235789",
                ),
            )
            assertTrue("手势签到应成功，实际: $okGesture", okGesture is SignExecutionResult.Success)
        } finally {
            ctx.endSign(gestureId)
        }

        val codeId = ctx.createSign(title = "Kotlin沙箱-签到码", otherId = 5, extra = mapOf("signCode" to "3579"))
        try {
            val badCode = ctx.executeStudentSign(
                "沙箱签到码",
                SignExecutionRequest(
                    courseId = ctx.courseId,
                    clazzId = ctx.classId,
                    activeId = codeId,
                    signCode = "0000",
                ),
            )
            assertTrue(badCode is SignExecutionResult.Rejected && badCode.message.contains("还剩"))
            val okCode = ctx.executeStudentSign(
                "沙箱签到码",
                SignExecutionRequest(
                    courseId = ctx.courseId,
                    clazzId = ctx.classId,
                    activeId = codeId,
                    signCode = "3579",
                ),
            )
            assertTrue("签到码签到应成功，实际: $okCode", okCode is SignExecutionResult.Success)
        } finally {
            ctx.endSign(codeId)
        }
    }

    private fun buildRuntime(): SandboxRuntime {
        val database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ChaoxingDatabase::class.java,
        ).allowMainThreadQueries().build()
        val cookieVault = AccountCookieVault(InMemoryAccountCookieStorage())
        val okHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(NETWORK_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(NETWORK_TIMEOUT_SEC, TimeUnit.SECONDS)
            .addInterceptor(AccountSessionInterceptor(cookieVault))
            .build()
        val executor = ChaoxingHttpExecutor(okHttp)
        val endpoints = ChaoxingEndpointConfig()
        val htmlParser = ChaoxingHtmlParser()
        val authRemote = ChaoxingAuthRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpoints,
            dispatchers = DefaultDispatcherProvider,
        )
        val remote = ChaoxingRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpoints,
            dispatchers = DefaultDispatcherProvider,
        )
        val licenseCoordinator = LicenseCoordinator(AlwaysUnlockedLicenseEngine(), TimeProvider.System)
        val cipher = object : ChaoxingCredentialCipher {
            override suspend fun encrypt(plainText: String, associatedData: String): String = "sandbox:$plainText"

            override suspend fun decrypt(cipherTextBase64: String, associatedData: String): String =
                cipherTextBase64.removePrefix("sandbox:")
        }
        val accountManager = ChaoxingAccountManager(
            accountDao = database.accountDao(),
            courseDao = database.courseDao(),
            authRemoteDataSource = authRemote,
            remoteDataSource = remote,
            cookieVault = cookieVault,
            credentialCipher = cipher,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider.System,
        )
        val dispatcher = SignStrategyDispatcher(
            remoteDataSource = remote,
            handlers = setOf(
                NormalSignActionHandler(remote),
                PhotoSignActionHandler(remote),
                QrCodeSignActionHandler(remote),
                LocationSignActionHandler(remote),
                CodeAndGestureSignActionHandler(remote),
            ),
            timeProvider = TimeProvider.System,
        )
        val rateLimiter = ChaoxingRateLimitCoordinator(
            globalLimiter = TokenBucketRateLimiter(CAPACITY, CAPACITY, REFILL_MS, TimeProvider.System),
            jitterStrategy = JitterStrategy { _, _ -> 0L },
            delayFn = {},
        )
        val coordinator = MultiAccountSignCoordinator(
            accountDao = database.accountDao(),
            signRecordDao = database.signRecordDao(),
            strategyDispatcher = dispatcher,
            rateLimitCoordinator = rateLimiter,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider.System,
            sessionBridge = accountManager,
        )
        return SandboxRuntime(database, executor, endpoints, authRemote, remote, accountManager, coordinator)
    }

    private class SandboxRuntime(
        val database: ChaoxingDatabase,
        val executor: ChaoxingHttpExecutor,
        val endpoints: ChaoxingEndpointConfig,
        val authRemote: ChaoxingAuthRemoteDataSource,
        val remote: ChaoxingRemoteDataSource,
        val accountManager: ChaoxingAccountManager,
        val coordinator: MultiAccountSignCoordinator,
    )

    private class SandboxContext(
        val runtime: SandboxRuntime,
        val teacherAccountId: String,
        val teacherFid: String,
        val studentAccountId: String,
        val courseId: Long,
        val classId: Long,
    ) {
        suspend fun executeStudentSign(title: String, request: SignExecutionRequest): SignExecutionResult =
            runtime.coordinator.executeForAccounts(
                targetAccountIds = listOf(studentAccountId),
                courseName = "沙箱班级",
                activityTitle = title,
                request = request,
            ).reports.single().result

        suspend fun createSign(title: String, otherId: Int, extra: Map<String, String> = emptyMap()): Long {
            val builder = "${runtime.endpoints.mobilelearnBaseUrl}/widget/sign/pcTeaSignController/save"
                .toHttpUrl().newBuilder()
                .addQueryParameter("title", title)
                .addQueryParameter("timeLong", "180000")
                .addQueryParameter("otherId", otherId.toString())
                .addQueryParameter("courseId", courseId.toString())
                .addQueryParameter("classId", classId.toString())
                .addQueryParameter("fid", teacherFid)
                .addQueryParameter("now", "1")
                .addQueryParameter("planId", "-1")
                .addQueryParameter("activeId", "0")
                .addQueryParameter("isClone", "0")
                .addQueryParameter("asynKey", "0")
                .addQueryParameter("isresult", "1")
                .addQueryParameter("ifphoto", "0")
                .addQueryParameter("ifrefreshewm", "0")
                .addQueryParameter("ifopenAddress", "0")
                .addQueryParameter("ifSkipWeek", "0")
                .addQueryParameter("lateMinute", "10")
            extra.forEach { (k, v) -> builder.setQueryParameter(k, v) }
            val request = Request.Builder()
                .url(builder.build())
                .tag(AccountContext::class.java, AccountContext(teacherAccountId))
                .get()
                .build()
            val resp = (runtime.executor.executeText(request) as AppResult.Success).data
            val obj = ChaoxingSafeJson.parseObjectOrNull(resp.body)!!
            assertEquals("创建沙箱活动失败: ${resp.body}", 1, obj.optInt("result"))
            return obj.optLong("data")!!
        }

        suspend fun fetchTeacherQrEnc(activeId: Long): String {
            val url = "${runtime.endpoints.mobilelearnBaseUrl}/v2/apis/sign/refreshQRCode".toHttpUrl().newBuilder()
                .addQueryParameter("activeId", activeId.toString())
                .addQueryParameter("time", System.currentTimeMillis().toString())
                .build()
            val request = Request.Builder()
                .url(url)
                .tag(AccountContext::class.java, AccountContext(teacherAccountId))
                .get()
                .build()
            val resp = (runtime.executor.executeText(request) as AppResult.Success).data
            return ChaoxingSafeJson.parseObjectOrNull(resp.body)
                ?.optObject("data")
                ?.optNonBlankString("enc")
                .orEmpty()
        }

        suspend fun endSign(activeId: Long) {
            val url = "${runtime.endpoints.mobilelearnBaseUrl}/pptSign/endSign".toHttpUrl().newBuilder()
                .addQueryParameter("activeId", activeId.toString())
                .addQueryParameter("classId", classId.toString())
                .addQueryParameter("fid", teacherFid)
                .addQueryParameter("courseId", courseId.toString())
                .addQueryParameter("appType", "15")
                .addQueryParameter("sys", "1")
                .build()
            val request = Request.Builder()
                .url(url)
                .tag(AccountContext::class.java, AccountContext(teacherAccountId))
                .get()
                .build()
            runtime.executor.executeText(request)
        }
    }

    private class AlwaysUnlockedLicenseEngine : LicenseEngine {
        private val unlocked = LicenseEntitlement(
            serialId = "SANDBOX",
            tier = LicenseTier.FULL,
            grantedScopes = setOf("*"),
            maxSubAccounts = MAX_SUB_ACCOUNTS,
            expiresAtEpochSec = null,
            isOfficialEngine = false,
        )
        override val state: StateFlow<LicenseState> = MutableStateFlow(LicenseState.Unlocked(unlocked))

        override suspend fun getDeviceChallenge(): String = "SANDBOX"

        override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> = Result.success(unlocked)

        override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

        override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

        override suspend fun clearLicense() = Unit
    }

    private fun loadEnvFile(name: String): Map<String, String> {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(MAX_PARENT_SEARCH_DEPTH) {
            val candidate = dir?.let { File(it, name) }
            if (candidate != null && candidate.isFile) {
                return candidate.readLines(Charsets.UTF_8)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith('#') && it.contains('=') }
                    .associate { line ->
                        val idx = line.indexOf('=')
                        line.substring(0, idx).trim() to line.substring(idx + 1).trim().trim('"', '\'')
                    }
            }
            dir = dir?.parentFile
        }
        return emptyMap()
    }

    companion object {
        private const val NETWORK_TIMEOUT_SEC = 20L
        private const val MAX_PARENT_SEARCH_DEPTH = 6
        private const val CAPACITY = 20
        private const val REFILL_MS = 1000L
        private const val MAX_SUB_ACCOUNTS = 5
        private const val TARGET_LAT_STR = "39.915000"
        private const val TARGET_LNG_STR = "116.404000"
        private const val TARGET_LAT = 39.915000
        private const val TARGET_LNG = 116.404000
        private const val OUT_OF_RANGE_LAT = 31.230400
        private const val OUT_OF_RANGE_LNG = 121.473700

        private fun buildUniqueJpegBytes(): ByteArray {
            val nonceBytes = ByteArray(JPEG_NONCE_LEN).also { SecureRandom().nextBytes(it) }
            val nonceAscii = nonceBytes.joinToString("") { "%02x".format(it) }.toByteArray(Charsets.US_ASCII)
            val commentLen = nonceAscii.size + JPEG_COM_LEN_HEADER
            return MINI_JPEG_BODY + byteArrayOf(
                0xFF.toByte(),
                0xFE.toByte(),
                0x00,
                commentLen.toByte(),
            ) + nonceAscii + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        }

        private const val JPEG_NONCE_LEN = 8
        private const val JPEG_COM_LEN_HEADER = 2

        private val MINI_JPEG_BODY = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x01, 0x00, 0x48, 0x00, 0x48, 0x00, 0x00, 0xFF.toByte(), 0xDB.toByte(), 0x00, 0x43, 0x00, 0x03, 0x02,
            0x02, 0x03, 0x02, 0x02, 0x03, 0x03, 0x03, 0x03, 0x04, 0x03, 0x03, 0x04, 0x05, 0x08, 0x05, 0x05, 0x04, 0x04,
            0x05, 0x0A, 0x07, 0x07, 0x06, 0x08, 0x0C, 0x0A, 0x0C, 0x0C, 0x0B, 0x0A, 0x0B, 0x0B, 0x0D, 0x0E, 0x12, 0x10,
            0x0D, 0x0E, 0x11, 0x0E, 0x0B, 0x0B, 0x10, 0x16, 0x10, 0x11, 0x13, 0x14, 0x15, 0x15, 0x15, 0x0C, 0x0F, 0x17,
            0x18, 0x16, 0x14, 0x18, 0x12, 0x14, 0x15, 0x14, 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x01,
            0x00, 0x01, 0x01, 0x01, 0x11, 0x00, 0xFF.toByte(), 0xC4.toByte(), 0x00, 0x14, 0x00, 0x01, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x09, 0xFF.toByte(), 0xC4.toByte(),
            0x00, 0x14, 0x10, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3F, 0x00, 0xD2.toByte(),
            0xCF.toByte(), 0x20,
        )
    }
}
