package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.dispatcher.DefaultDispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseEngine
import io.github.onprs.universitytoolbox.core.license.api.LicenseEntitlement
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.license.api.LockReason
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingCredentialCipher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingDatabase
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActiveDetail
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActivityStatus
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingAuthRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHtmlParser
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHttpExecutor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingLoginCipher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSignType
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountSessionInterceptor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.InMemoryAccountCookieStorage
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.device.ChaoxingSharedAccountCodec
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.device.ChaoxingSharedAccountPayload
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.JitterStrategy
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.TokenBucketRateLimiter
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.CodeAndGestureSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.LocationSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.NormalSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.PhotoSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.QrCodeSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignAccountIdentity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionRequest
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignMissingField
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class ChaoxingQuotaAndSignStrategyTest {
    private lateinit var server: MockWebServer
    private lateinit var database: ChaoxingDatabase
    private lateinit var licenseEngine: FakeLicenseEngine
    private lateinit var accountManager: ChaoxingAccountManager
    private lateinit var signDispatcher: SignStrategyDispatcher
    private lateinit var batchCoordinator: MultiAccountSignCoordinator
    private lateinit var cookieVault: AccountCookieVault
    private lateinit var authRemote: ChaoxingAuthRemoteDataSource

    private var currentActiveInfoJson: String = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
    private var currentPreSignHtml: String = "<div class='zhuangtai'>进行中</div>"
    private var preSignHttpStatus: Int = HTTP_OK
    private var forcedLoginUid: Long? = null
    private var profileFid: Long = 100L
    private val recordedRequests = CopyOnWriteArrayList<String>()
    private val recordedUserAgents = CopyOnWriteArrayList<Pair<String, String>>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        configureMockDispatcher()

        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ChaoxingDatabase::class.java,
        )
            .allowMainThreadQueries()
            .build()

        licenseEngine = FakeLicenseEngine()
        val licenseCoordinator = LicenseCoordinator(licenseEngine, TimeProvider { FIXED_NOW_MS })
        val cookieVault = AccountCookieVault(InMemoryAccountCookieStorage())
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor(AccountSessionInterceptor(cookieVault))
            .build()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val endpoints = ChaoxingEndpointConfig(
            passportBaseUrl = baseUrl,
            ssoBaseUrl = baseUrl,
            mooc1ApiBaseUrl = baseUrl,
            mooc2AnsBaseUrl = baseUrl,
            mobilelearnBaseUrl = baseUrl,
            panYzBaseUrl = baseUrl,
            captchaBaseUrl = baseUrl,
            photoBaseUrl = baseUrl,
        )
        val executor = ChaoxingHttpExecutor(client)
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

        val testCipher = object : ChaoxingCredentialCipher {
            override suspend fun encrypt(plainText: String, associatedData: String): String =
                "enc($associatedData):$plainText"

            override suspend fun decrypt(cipherTextBase64: String, associatedData: String): String =
                cipherTextBase64.substringAfter(":")
        }

        initCoordinators(licenseCoordinator, cookieVault, authRemote, remote, testCipher)
    }

    private fun initCoordinators(
        licenseCoordinator: LicenseCoordinator,
        cookieVault: AccountCookieVault,
        authRemote: ChaoxingAuthRemoteDataSource,
        remote: ChaoxingRemoteDataSource,
        testCipher: ChaoxingCredentialCipher,
    ) {
        this.cookieVault = cookieVault
        this.authRemote = authRemote
        accountManager = ChaoxingAccountManager(
            accountDao = database.accountDao(),
            courseDao = database.courseDao(),
            authRemoteDataSource = authRemote,
            remoteDataSource = remote,
            cookieVault = cookieVault,
            credentialCipher = testCipher,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        signDispatcher = SignStrategyDispatcher(
            remoteDataSource = remote,
            handlers = setOf(
                NormalSignActionHandler(remote),
                PhotoSignActionHandler(remote),
                QrCodeSignActionHandler(remote),
                LocationSignActionHandler(remote),
                CodeAndGestureSignActionHandler(remote),
            ),
        )

        val rateLimiter = ChaoxingRateLimitCoordinator(
            globalLimiter = TokenBucketRateLimiter(
                capacity = RATE_LIMIT_CAPACITY,
                refillTokens = RATE_LIMIT_CAPACITY,
                refillPeriodMs = RATE_LIMIT_PERIOD_MS,
                timeProvider = TimeProvider { FIXED_NOW_MS },
            ),
            jitterStrategy = JitterStrategy { _, _ -> 0L },
            delayFn = {},
        )

        batchCoordinator = MultiAccountSignCoordinator(
            accountDao = database.accountDao(),
            signRecordDao = database.signRecordDao(),
            strategyDispatcher = signDispatcher,
            rateLimitCoordinator = rateLimiter,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.close()
    }

    @Test
    fun `enforces license tier gate and maxSubAccounts quota when binding accounts`() = runTest {
        // 1. 未激活态拒绝访问
        licenseEngine.setState(LicenseState.Locked(LockReason.NOT_ACTIVATED, "DEV-01"))
        assertTrue(accountManager.bindWithPassword("13800000001", "pwd") is AccountBindResult.LicenseDenied)

        // 2. FREE 等级不足以访问学习通（STANDARD 级）
        licenseEngine.setUnlocked(LicenseTier.FREE, maxSubAccounts = 0)
        assertTrue(accountManager.bindWithPassword("13800000001", "pwd") is AccountBindResult.LicenseDenied)

        // 3. STANDARD（允许 1 个子账号）：主账号 + 1 个子账号成功，第 2 个子账号被配额门禁拦截
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        val primaryBind = accountManager.bindWithPassword("13800000001", "pwd1")
        assertTrue(primaryBind is AccountBindResult.Bound && primaryBind.account.isPrimary)

        val subBind = accountManager.bindWithPassword("13800000002", "pwd2")
        assertTrue(subBind is AccountBindResult.Bound && !subBind.account.isPrimary)

        val exceeded = accountManager.bindWithPassword("13800000003", "pwd3")
        assertEquals(AccountBindResult.QuotaExceeded(maxSubAccounts = 1, currentSubAccounts = 1), exceeded)

        // 4. 重复刷新已绑定账号不消耗新增配额
        val refreshPrimary = accountManager.bindWithPassword("13800000001", "pwd1")
        assertTrue(refreshPrimary is AccountBindResult.Bound)
    }

    @Test
    fun `dispatches normal photo qr location gesture signout and captcha strategies accurately`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9001",
            uid = "9001",
            fid = "100",
            maskedAccount = "138****0001",
            displayName = "同学甲",
        )
        val baseReq = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L)

        // 普通签到
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        assertTrue(signDispatcher.dispatch(identity, baseReq).result is SignExecutionResult.Success)

        // 拍照签退（activeType = 74, ifphoto = 1）缺图挂起 -> 传图后上传并提交成功
        currentActiveInfoJson = activeInfoJson(activeType = 74, otherId = 0, ifPhoto = 1, needVcode = 0)
        val missingPhoto = signDispatcher.dispatch(identity, baseReq).result
        assertEquals(
            SignExecutionResult.RequiresExtraInput(SignMissingField.PHOTO_IMAGE, "该签到需要上传现场照片"),
            missingPhoto,
        )
        val photoRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(photoBytes = byteArrayOf(1, 2, 3), photoFileName = "proof.jpg"),
        ).result
        assertTrue(photoRes is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("objectId=obj_photo_99") })

        // 二维码签到
        currentActiveInfoJson = activeInfoJson(otherId = 2, ifPhoto = 0, needVcode = 0)
        val qrRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(rawQrContent = "SIGNIN:aid=7001&source=15&Code=K1&enc=QR_ENC_88"),
        ).result
        assertTrue(qrRes is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("enc=QR_ENC_88") })

        // 位置签到
        currentActiveInfoJson = activeInfoJson(otherId = 4, ifPhoto = 0, needVcode = 0)
        val locRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(latitude = 30.5, longitude = 114.3, address = "教学楼A"),
        ).result
        assertTrue(locRes is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("ifTiJiao=1") })

        // 手势/签到码签到
        currentActiveInfoJson = activeInfoJson(otherId = 3, ifPhoto = 0, needVcode = 0)
        val gestureRes = signDispatcher.dispatch(identity, baseReq.copy(signCode = "1235789")).result
        assertTrue(gestureRes is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("signCode=1235789") })

        // 行为验证码挂起与回填恢复
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 1)
        val captchaSuspended = signDispatcher.dispatch(identity, baseReq).result
        assertTrue(captchaSuspended is SignExecutionResult.RequiresCaptcha)
        val resumed = signDispatcher.dispatch(identity, baseReq.copy(captchaValidate = "valid_ticket_01")).result
        assertTrue(resumed is SignExecutionResult.Success)
    }

    @Test
    fun `aligns request clazzId with account active detail and submits client useragent`() = runTest {
        val clientUserAgent = "Dalvik/2.1.0 (Linux; U; Android 14; TestModel Build/UP1A) (device:TestModel)"
        val identity = SignAccountIdentity(
            accountId = "cx_9101",
            uid = "9101",
            fid = "100",
            maskedAccount = "138****9101",
            displayName = "同学乙",
            deviceCode = "DC_9101",
            clientUserAgent = clientUserAgent,
        )
        currentActiveInfoJson = activeInfoJson(otherId = 4, ifPhoto = 0, needVcode = 0, clazzId = 2002L)
        recordedRequests.clear()
        recordedUserAgents.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(
                courseId = 2001L,
                clazzId = 1001L,
                activeId = 7001L,
                latitude = 30.5,
                longitude = 114.3,
                address = "教学楼A",
            ),
        ).result

        assertTrue(result is SignExecutionResult.Success)
        val preSignRequest = recordedRequests.first { it.startsWith("/newsign/preSign") }
        assertTrue(preSignRequest.contains("classId=2002"))
        assertEquals(
            clientUserAgent,
            recordedUserAgents.first { it.first.startsWith("/newsign/preSign") }.second,
        )
        val submitRequest = recordedRequests.first { it.startsWith("/pptSign/stuSignajax") }
        val submitUrl = "http://localhost$submitRequest".toHttpUrl()
        assertEquals(clientUserAgent, submitUrl.queryParameter("useragent"))
        assertEquals(
            clientUserAgent,
            recordedUserAgents.first { it.first.startsWith("/pptSign/stuSignajax") }.second,
        )
        assertEquals("DC_9101", submitUrl.queryParameter("deviceCode"))
    }

    @Test
    fun `rejects pre sign page bound to a different class`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9201",
            uid = "9201",
            fid = "100",
            maskedAccount = "138****9201",
            displayName = "同学丙",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0, clazzId = 1001L)
        currentPreSignHtml = """
            <input id="activeId" value="7001"/>
            <input id="courseId" value="2001"/>
            <input id="classId" value="9999"/>
            <input id="puid" value="9201"/>
        """.trimIndent()
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result

        assertEquals(
            SignExecutionResult.Rejected("该账号所在班级与当前课程班级不一致，请确认该账号已加入本课程班级后重试"),
            result,
        )
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `aborts submission when pre sign page fails to load`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9301",
            uid = "9301",
            fid = "100",
            maskedAccount = "138****9301",
            displayName = "同学丁",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        preSignHttpStatus = HTTP_SERVER_ERROR
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result

        assertTrue(result is SignExecutionResult.Failed)
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `validates local inputs before requesting pre sign`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9401",
            uid = "9401",
            fid = "100",
            maskedAccount = "138****9401",
            displayName = "同学戊",
        )
        currentActiveInfoJson = activeInfoJson(activeType = 74, otherId = 0, ifPhoto = 1, needVcode = 0)
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result

        assertEquals(
            SignExecutionResult.RequiresExtraInput(SignMissingField.PHOTO_IMAGE, "该签到需要上传现场照片"),
            result,
        )
        assertTrue(recordedRequests.none { it.startsWith("/newsign/preSign") })
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `aborts submission when pre sign returns client error`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9501",
            uid = "9501",
            fid = "100",
            maskedAccount = "138****9501",
            displayName = "同学己",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        preSignHttpStatus = HTTP_CLIENT_ERROR
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result

        assertTrue(result is SignExecutionResult.Failed)
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `does not treat already signed hint as terminal for sign out`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9601",
            uid = "9601",
            fid = "100",
            maskedAccount = "138****9601",
            displayName = "同学庚",
        )
        currentActiveInfoJson = activeInfoJson(
            activeType = 74,
            otherId = 0,
            ifPhoto = 0,
            needVcode = 0,
            ifOpenAddress = 1,
        )
        currentPreSignHtml = "<div class='zhuangtai'>已签到，待签退</div>"
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(
                courseId = 2001L,
                clazzId = 1001L,
                activeId = 7001L,
                latitude = 36.007,
                longitude = 120.128,
                address = "J7教学楼",
            ),
        ).result

        assertTrue(result is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `treats explicit already signed hint as terminal for regular sign`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9701",
            uid = "9701",
            fid = "100",
            maskedAccount = "138****9701",
            displayName = "同学辛",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        currentPreSignHtml = "<div class='zhuangtai'>您已签到</div>"
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result

        assertTrue(result is SignExecutionResult.AlreadySigned)
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `reuses prefetched detail only for the originating account`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleDbAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleDbAccount("cx_2", isPrimary = false))
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0, clazzId = 2002L)
        recordedRequests.clear()

        batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_2", "cx_1"),
            courseName = "软件工程",
            activityTitle = "随堂点名",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
            prefetchedDetail = prefetchedActiveDetail(clazzId = 1111L),
            prefetchedDetailAccountId = "cx_1",
        )

        val preSignRequests = recordedRequests.filter { it.startsWith("/newsign/preSign") }
        assertEquals(2, preSignRequests.size)
        assertTrue(preSignRequests[0].contains("classId=2002"))
        assertTrue(preSignRequests[1].contains("classId=1111"))
    }

    @Test
    fun `does not reuse prefetch when originating account is not selected`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleDbAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleDbAccount("cx_2", isPrimary = false))
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0, clazzId = 2002L)
        recordedRequests.clear()

        batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_2"),
            courseName = "软件工程",
            activityTitle = "随堂点名",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
            prefetchedDetail = prefetchedActiveDetail(clazzId = 1111L),
            prefetchedDetailAccountId = "cx_1",
        )

        val preSignRequests = recordedRequests.filter { it.startsWith("/newsign/preSign") }
        assertEquals(1, preSignRequests.size)
        assertTrue(preSignRequests[0].contains("classId=2002"))
    }

    @Test
    fun `rejects login that resolves to another account without migrating its session`() = runTest {
        val result = authRemote.loginWithPassword(
            provisionalAccountId = "provisional_identity_check",
            accountInput = "13800000001",
            plainPassword = "pwd_identity",
            fid = "100",
            expectedCanonicalAccountId = "cx_0",
        )

        assertTrue(result is AppResult.Failure)
        assertTrue((result as AppResult.Failure).error is DomainError.Unauthorized)
        assertTrue(cookieVault.getAllCookies("provisional_identity_check").isEmpty())
    }

    @Test
    fun `repair does not clear another bound account session`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        val accountA = (accountManager.bindWithPassword("13800000001", "pwd_a") as AccountBindResult.Bound).account
        val accountB = (accountManager.bindWithPassword("13800000002", "pwd_b") as AccountBindResult.Bound).account
        cookieVault.saveFromResponse(
            accountA.accountId,
            listOf(
                Cookie.Builder().name("UID").value("1001").domain("localhost").path("/").build(),
            ),
        )
        val aBefore = cookieVault.getAllCookies(accountA.accountId)
        assertTrue(aBefore.isNotEmpty())

        forcedLoginUid = accountA.uid.toLong()
        val repaired = accountManager.repairSessionIfPossible(accountB.accountId)

        assertFalse(repaired)
        assertEquals(aBefore, cookieVault.getAllCookies(accountA.accountId))
        forcedLoginUid = null
    }

    @Test
    fun `repair writes back changed fid and ignores placeholder fid`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        val bound = (accountManager.bindWithPassword("13800000001", "pwd_fid") as AccountBindResult.Bound).account
        assertEquals("100", bound.fid)

        profileFid = 200L
        assertTrue(accountManager.repairSessionIfPossible(bound.accountId))
        assertEquals("200", database.accountDao().getById(bound.accountId)?.fid)

        profileFid = 0L
        assertTrue(accountManager.repairSessionIfPossible(bound.accountId))
        assertEquals("200", database.accountDao().getById(bound.accountId)?.fid)
        profileFid = 100L
    }

    @Test
    fun `requires and submits location coordinates for signCode and signOut when ifopenAddress enabled`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9001",
            uid = "9001",
            fid = "100",
            maskedAccount = "138****0001",
            displayName = "同学甲",
        )
        val baseReq = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L)

        // 签到码（otherId = 5）叠加位置范围校验（ifopenAddress = 1）：必须同时要求并携带签到码与经纬度
        currentActiveInfoJson = activeInfoJson(otherId = 5, ifPhoto = 0, needVcode = 0, ifOpenAddress = 1)
        val missingCodeFirst = signDispatcher.dispatch(identity, baseReq).result
        assertEquals(
            SignExecutionResult.RequiresExtraInput(SignMissingField.SIGN_CODE, "请输入教师公布的签到码"),
            missingCodeFirst,
        )
        val missingLocationSecond = signDispatcher.dispatch(identity, baseReq.copy(signCode = "6789")).result
        assertEquals(
            SignExecutionResult.RequiresExtraInput(
                SignMissingField.LOCATION_COORDINATE,
                "该签到开启了位置范围校验，请先选择签到地点",
            ),
            missingLocationSecond,
        )
        recordedRequests.clear()
        val codeWithLocOk = signDispatcher.dispatch(
            identity,
            baseReq.copy(signCode = "6789", latitude = 36.007, longitude = 120.128, address = "J7教学楼"),
        ).result
        assertTrue(codeWithLocOk is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("signCode=6789") && it.contains("ifTiJiao=1") })

        // 签退（activeType = 74）叠加位置范围校验（ifopenAddress = 1）：必须校验并提交经纬度
        currentActiveInfoJson = activeInfoJson(
            activeType = 74,
            otherId = 0,
            ifPhoto = 0,
            needVcode = 0,
            ifOpenAddress = 1,
        )
        val signOutMissingLoc = signDispatcher.dispatch(identity, baseReq).result
        assertEquals(
            SignExecutionResult.RequiresExtraInput(
                SignMissingField.LOCATION_COORDINATE,
                "该活动开启了位置范围校验，请先选择签到地点",
            ),
            signOutMissingLoc,
        )
        recordedRequests.clear()
        val signOutWithLocOk = signDispatcher.dispatch(
            identity,
            baseReq.copy(latitude = 36.007, longitude = 120.128, address = "J7教学楼"),
        ).result
        assertTrue(signOutWithLocOk is SignExecutionResult.Success)
        assertTrue(recordedRequests.any { it.contains("latitude=36.007") && it.contains("ifTiJiao=1") })
    }

    @Test
    fun `batch coordinator records outcomes and enforces downgraded subaccount quota`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        database.accountDao().upsert(sampleDbAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleDbAccount("cx_2", isPrimary = false))
        database.accountDao().upsert(sampleDbAccount("cx_3", isPrimary = false))

        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        val summary = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_1", "cx_2", "cx_3"),
            courseName = "软件工程",
            activityTitle = "随堂点名",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        )

        assertEquals(3, summary.reports.size)
        assertTrue(summary.reports[0].result is SignExecutionResult.Success)
        assertTrue(summary.reports[1].result is SignExecutionResult.Success)
        assertTrue(summary.reports[2].result is SignExecutionResult.QuotaRestricted)

        val savedRecords = database.signRecordDao().observeRecent().first()
        assertEquals(3, savedRecords.size)
        val snapshots = savedRecords.mapNotNull { it.environmentSnapshot }
        assertEquals(2, snapshots.size)
        assertTrue(snapshots.all { it.contains("appliedClazzId=1001") })
        assertTrue(snapshots.all { it.contains("preSignStatusHint=进行中") })
    }

    @Test
    fun `share link imports unified device code and submits distinct deviceCode per account`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)

        // 1. 主账号密码登录：默认绑定本机统一设备码，并支持导出分享包
        val primaryBound = accountManager.bindWithPassword("13800000001", "pwd_primary") as AccountBindResult.Bound
        assertTrue(primaryBound.account.isUnifiedDeviceCode)
        val shareBundleRes = accountManager.createShareBundle(primaryBound.account.accountId)
        assertTrue(shareBundleRes is AppResult.Success)
        val primaryShareUrl = (shareBundleRes as AppResult.Success).data.shareUrl
        assertTrue(primaryShareUrl.contains("dc="))

        // 2. 子账号先使用普通密码登录：分配独立固定随机设备码（isUnifiedDeviceCode = false）
        val subPlainBound = accountManager.bindWithPassword("13800000002", "pwd_sub") as AccountBindResult.Bound
        assertFalse(subPlainBound.account.isUnifiedDeviceCode)
        assertTrue(subPlainBound.account.deviceCode.isNotBlank())
        assertNotEquals(primaryBound.account.deviceCode, subPlainBound.account.deviceCode)

        // 3. 子账号随后通过绑定分享链接重新导入：原地升级为统一设备码，无需先解绑
        val subShareUrl = ChaoxingSharedAccountCodec.encodeShareUrl(
            ChaoxingSharedAccountPayload(
                accountInput = "13800000002",
                encryptedPassword = ChaoxingLoginCipher.encrypt("pwd_sub"),
                displayName = "代签同学",
                deviceCode = "OWNER_UNIFIED_DC_888",
                uniqueId = "owner_uid_888",
                deviceModel = "24031PN0DC",
            ),
        )
        val imported = accountManager.importFromSharedText(subShareUrl) as AccountBindResult.Bound
        assertEquals(subPlainBound.account.accountId, imported.account.accountId)
        assertTrue(imported.updatedDeviceBindingOnly)
        assertTrue(imported.account.isUnifiedDeviceCode)
        assertEquals("OWNER_UNIFIED_DC_888", imported.account.deviceCode)

        // 4. 协同签到时每个账号均在 stuSignajax 请求中提交各自绑定的 deviceCode
        recordedRequests.clear()
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        val summary = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf(primaryBound.account.accountId, imported.account.accountId),
            courseName = "计算机网络",
            activityTitle = "课堂签到",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        )
        assertTrue(summary.reports.all { it.result is SignExecutionResult.Success })
        assertTrue(recordedRequests.any { it.contains("deviceCode=${primaryBound.account.deviceCode}") })
        assertTrue(recordedRequests.any { it.contains("deviceCode=OWNER_UNIFIED_DC_888") })
    }

    private fun configureMockDispatcher() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedRequests += request.target
                recordedUserAgents += request.target to request.headers["User-Agent"].orEmpty()
                val path = request.target
                return when {
                    path.startsWith("/mlogin") -> MockResponse.Builder()
                        .code(HTTP_OK)
                        .addHeader("Set-Cookie", "JSESSIONID=sid_mock; Path=/")
                        .body("<html/>")
                        .build()

                    path.startsWith("/fanyalogin") -> handleMockLogin(request)
                    path.startsWith("/apis/login/userLogin4Uname.do") -> handleMockProfile(request)
                    path.startsWith("/v2/apis/active/getPPTActiveInfo") ->
                        MockResponse.Builder().code(HTTP_OK).body(currentActiveInfoJson).build()

                    path.startsWith("/newsign/preSign") ->
                        if (preSignHttpStatus != HTTP_OK) {
                            MockResponse.Builder().code(preSignHttpStatus).body("").build()
                        } else {
                            MockResponse.Builder().code(HTTP_OK).body(currentPreSignHtml).build()
                        }

                    path.startsWith("/widget/sign/pcStuSignController/checkSignCode") ->
                        MockResponse.Builder().code(HTTP_OK).body("{\"result\":1}").build()

                    path.startsWith("/api/token/uservalid") ->
                        MockResponse.Builder().code(HTTP_OK).body("{\"result\":true,\"_token\":\"tok_123\"}").build()

                    path.startsWith("/upload") ->
                        MockResponse.Builder()
                            .code(HTTP_OK)
                            .body("{\"result\":true,\"objectId\":\"obj_photo_99\"}")
                            .build()

                    path.startsWith("/pptSign/stuSignajax") ->
                        MockResponse.Builder().code(HTTP_OK).body("success").build()

                    else -> MockResponse.Builder().code(HTTP_OK).body("{\"result\":1}").build()
                }
            }
        }
    }

    private fun handleMockLogin(request: RecordedRequest): MockResponse {
        val body = request.body?.utf8().orEmpty()
        val uidSuffix = body.hashCode().toUInt().toString().take(4)
        val uid = forcedLoginUid ?: "90$uidSuffix".toLong()
        return MockResponse.Builder()
            .code(HTTP_OK)
            .addHeader("Set-Cookie", "UID=$uid; Path=/")
            .addHeader("Set-Cookie", "_d=1700000000; Path=/")
            .addHeader("Set-Cookie", "vc3=vc3_$uidSuffix; Path=/; HttpOnly")
            .addHeader("Set-Cookie", "uf=uf_$uidSuffix; Path=/; HttpOnly")
            .body("{\"status\":true,\"url\":\"http://i.mooc.chaoxing.com\"}")
            .build()
    }

    private fun handleMockProfile(request: RecordedRequest): MockResponse {
        val cookie = request.headers["Cookie"].orEmpty()
        val uid = forcedLoginUid
            ?: Regex("""UID=(\d+)""").find(cookie)?.groupValues?.get(1)?.toLongOrNull()
            ?: 90001L
        val payload = """
            {
              "result": 1,
              "msg": {
                "uid": $uid,
                "puid": $uid,
                "fid": $profileFid,
                "name": "示例用户$uid",
                "phone": "13800138000",
                "schoolname": "示例高校"
              }
            }
        """.trimIndent()
        return MockResponse.Builder().code(HTTP_OK).body(payload).build()
    }

    private fun activeInfoJson(
        activeType: Int = 2,
        otherId: Int,
        ifPhoto: Int,
        needVcode: Int,
        ifOpenAddress: Int = if (otherId == 4) 1 else 0,
        clazzId: Long = 1001L,
        activeId: Long = 7001L,
    ): String = """
        {
          "result": 1,
          "msg": "success",
          "data": {
            "id": $activeId,
            "clazzid": $clazzId,
            "name": "课堂签到",
            "activeType": $activeType,
            "otherId": $otherId,
            "status": 1,
            "ifphoto": $ifPhoto,
            "ifNeedVCode": $needVcode,
            "ifopenAddress": $ifOpenAddress,
            "starttime": 1700000000000
          }
        }
    """.trimIndent()

    private fun prefetchedActiveDetail(clazzId: Long): ChaoxingActiveDetail = ChaoxingActiveDetail(
        activeId = 7001L,
        clazzId = clazzId,
        title = "课堂签到",
        activeType = 2,
        otherId = 0,
        signType = ChaoxingSignType.NORMAL,
        isSignOut = false,
        activityStatus = ChaoxingActivityStatus.IN_PROGRESS,
        requiresPhoto = false,
        requiresLocation = false,
        requiresCaptcha = false,
        dynamicQr = false,
        qrRefreshSeconds = 0,
        preventCheat = false,
        requireFace = false,
        requireWeChat = false,
        locationText = null,
        locationRangeMeters = null,
        targetLatitude = null,
        targetLongitude = null,
        targetLatitudeGd = null,
        targetLongitudeGd = null,
        signInId = null,
        signOutDurationMs = null,
        startTimeMs = FIXED_NOW_MS,
        endTimeMs = null,
        serverNowMs = null,
        releaseNum = 0,
        attendNum = 0,
    )

    private fun sampleDbAccount(accountId: String, isPrimary: Boolean): ChaoxingAccountEntity = ChaoxingAccountEntity(
        accountId = accountId,
        uid = accountId.removePrefix("cx_"),
        fid = "100",
        maskedAccount = "138****000$accountId",
        displayName = "用户$accountId",
        schoolName = "示例大学",
        avatarUrl = "",
        encryptedPasswordCiphertext = null,
        encryptedCookieVaultRef = accountId,
        isPrimary = isPrimary,
        isEnabled = true,
        sessionStatus = ChaoxingAccountManager.SESSION_ACTIVE,
        lastVerifiedAtMs = FIXED_NOW_MS,
        createdAtMs = FIXED_NOW_MS,
    )

    private class FakeLicenseEngine : LicenseEngine {
        private val mutableState = MutableStateFlow<LicenseState>(
            LicenseState.Locked(LockReason.NOT_ACTIVATED, "DEV-INIT"),
        )
        override val state: StateFlow<LicenseState> = mutableState

        fun setState(newState: LicenseState) {
            mutableState.value = newState
        }

        fun setUnlocked(tier: LicenseTier, maxSubAccounts: Int) {
            mutableState.value = LicenseState.Unlocked(
                LicenseEntitlement(
                    serialId = "SN-TEST",
                    tier = tier,
                    grantedScopes = setOf("*"),
                    maxSubAccounts = maxSubAccounts,
                    expiresAtEpochSec = null,
                    isOfficialEngine = false,
                ),
            )
        }

        override suspend fun getDeviceChallenge(): String = "DEV-INIT"

        override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
            Result.failure(UnsupportedOperationException())

        override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

        override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

        override suspend fun clearLicense() = Unit
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_CLIENT_ERROR = 404
        private const val HTTP_SERVER_ERROR = 500
        private const val FIXED_NOW_MS = 1_700_000_000_000L
        private const val RATE_LIMIT_CAPACITY = 20
        private const val RATE_LIMIT_PERIOD_MS = 1000L
    }
}
