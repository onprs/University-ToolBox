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
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSafeJson
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSignType
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.optDouble
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.optInt
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.optNonBlankString
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.optObject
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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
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
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    private var currentSignAjaxResponse: String = "success"
    private var preSignHttpStatus: Int = HTTP_OK
    private var forcedLoginUid: Long? = null
    private var forcedProfilePuid: Long? = null
    private var profileFid: Long = 100L
    private var currentCheckSignCodeBody: String = "{\"result\":1}"
    private var currentAttendInfoBody: String = "{\"result\":1,\"data\":{\"id\":null,\"activeId\":7001,\"status\":0}}"
    private var recordedPanUploadPuid: String? = null
    private var failNextPanUploadWithAuthError: Boolean = false
    private val recordedPanUploadBodies = CopyOnWriteArrayList<ByteArray>()
    private val jitterDelaysRecorded = CopyOnWriteArrayList<Long>()
    private val recordedRequests = CopyOnWriteArrayList<String>()
    private val recordedUserAgents = CopyOnWriteArrayList<Pair<String, String>>()
    private val recordedSignSubmissions = CopyOnWriteArrayList<RecordedSignSubmission>()

    private data class RecordedSignSubmission(
        val method: String,
        val target: String,
        val contentType: String,
        val userAgent: String,
        val referer: String,
        val origin: String,
        val requestedWith: String,
        val formParams: Map<String, String>,
    )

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
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        val rateLimiter = ChaoxingRateLimitCoordinator(
            globalLimiter = TokenBucketRateLimiter(
                capacity = RATE_LIMIT_CAPACITY,
                refillTokens = RATE_LIMIT_CAPACITY,
                refillPeriodMs = RATE_LIMIT_PERIOD_MS,
                timeProvider = TimeProvider { FIXED_NOW_MS },
            ),
            jitterStrategy = JitterStrategy { minDelayMs, _ -> minDelayMs },
            delayFn = { delayMs -> jitterDelaysRecorded += delayMs },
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

        // 拍照签退（activeType = 74, ifphoto = 1）缺图在本地拦截（不请求 preSign/stuSignajax）-> 传图后上传并提交成功
        currentActiveInfoJson = activeInfoJson(activeType = 74, otherId = 0, ifPhoto = 1, needVcode = 0)
        recordedRequests.clear()
        val missingPhoto = signDispatcher.dispatch(identity, baseReq).result
        assertEquals(
            SignExecutionResult.RequiresExtraInput(SignMissingField.PHOTO_IMAGE, "该签到需要上传现场照片"),
            missingPhoto,
        )
        assertTrue(recordedRequests.none { it.startsWith("/newsign/preSign") })
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
        val photoRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(photoBytes = byteArrayOf(1, 2, 3), photoFileName = "proof.jpg"),
        ).result
        assertTrue(photoRes is SignExecutionResult.Success)
        assertTrue(recordedSignSubmissions.any { it.formParams["objectId"] == "obj_photo_99" })

        // 二维码签到
        currentActiveInfoJson = activeInfoJson(otherId = 2, ifPhoto = 0, needVcode = 0)
        val qrRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(rawQrContent = "SIGNIN:aid=7001&source=15&Code=K1&enc=QR_ENC_88"),
        ).result
        assertTrue(qrRes is SignExecutionResult.Success)
        assertTrue(recordedSignSubmissions.any { it.formParams["enc"] == "QR_ENC_88" })

        // 位置签到
        currentActiveInfoJson = activeInfoJson(otherId = 4, ifPhoto = 0, needVcode = 0)
        val locRes = signDispatcher.dispatch(
            identity,
            baseReq.copy(latitude = 30.5, longitude = 114.3, address = "教学楼A"),
        ).result
        assertTrue(locRes is SignExecutionResult.Success)
        assertTrue(recordedSignSubmissions.any { it.formParams["ifTiJiao"] == "1" })

        // 手势/签到码签到
        currentActiveInfoJson = activeInfoJson(otherId = 3, ifPhoto = 0, needVcode = 0)
        val gestureRes = signDispatcher.dispatch(identity, baseReq.copy(signCode = "1235789")).result
        assertTrue(gestureRes is SignExecutionResult.Success)
        assertTrue(recordedSignSubmissions.any { it.formParams["signCode"] == "1235789" })

        // 行为验证码挂起与回填恢复
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 1)
        val captchaSuspended = signDispatcher.dispatch(identity, baseReq).result
        assertTrue(captchaSuspended is SignExecutionResult.RequiresCaptcha)
        val resumed = signDispatcher.dispatch(identity, baseReq.copy(captchaValidate = "valid_ticket_01")).result
        assertTrue(resumed is SignExecutionResult.Success)
    }

    @Test
    fun `aligns request clazzId with account active detail and submits client useragent via form POST`() = runTest {
        val clientUserAgent =
            "Mozilla/5.0 (Linux; Android 14; TestModel Build/UP1A; wv) AppleWebKit/537.36 (device:TestModel)"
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
        recordedSignSubmissions.clear()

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
        val submission = recordedSignSubmissions.single()
        assertEquals("POST", submission.method)
        assertEquals("/pptSign/stuSignajax", submission.target)
        assertTrue(submission.contentType.contains("application/x-www-form-urlencoded"))
        assertTrue(submission.contentType.contains("UTF-8", ignoreCase = true))
        assertEquals("XMLHttpRequest", submission.requestedWith)
        assertTrue(submission.referer.contains("/newsign/preSign"))
        assertTrue(submission.referer.contains("classId=2002"))
        assertTrue(submission.origin.startsWith("http://"))
        assertEquals(clientUserAgent, submission.userAgent)
        assertEquals(clientUserAgent, submission.formParams["useragent"])
        assertEquals("DC_9101", submission.formParams["deviceCode"])
        assertEquals("2001", submission.formParams["courseId"])
        assertEquals("30.500000", submission.formParams["latitude"])
        assertEquals("114.300000", submission.formParams["longitude"])
        assertEquals("1", submission.formParams["ifTiJiao"])
        assertEquals("-1", submission.formParams["vpProbability"])
        assertEquals("", submission.formParams["vpStrategy"])
        val locationResultObj = ChaoxingSafeJson.parseObjectOrNull(submission.formParams["locationResult"].orEmpty())
        assertNotNull(locationResultObj)
        assertEquals(1, locationResultObj!!.optInt("result"))
        assertEquals("教学楼A", locationResultObj.optNonBlankString("address"))
        assertEquals(0, locationResultObj.optObject("mockData")?.optInt("strategy"))
        assertEquals(-1, locationResultObj.optObject("mockData")?.optInt("probability"))
    }

    @Test
    fun `qr sign with location sends outer minus one coordinates and location plus locationResult json`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9801",
            uid = "9801",
            fid = "122",
            maskedAccount = "159****5563",
            displayName = "子账号同学",
            deviceCode = "DC_9801",
        )
        currentActiveInfoJson = activeInfoJson(
            otherId = 2,
            ifPhoto = 0,
            needVcode = 0,
            ifOpenAddress = 1,
            ifRefreshEwm = 1,
            ewmRefreshTime = 8,
        )
        recordedSignSubmissions.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(
                courseId = 269025030L,
                clazzId = 159288992L,
                activeId = 7001L,
                rawQrContent = "https://mobilelearn.chaoxing.com/widget/sign/e?id=7001&c=460377&enc=LIVE_ENC_99",
                latitude = 36.007991,
                longitude = 120.133640,
                address = "山东省青岛市黄岛区碧波路山东科技大学",
            ),
        ).result

        assertTrue(result is SignExecutionResult.Success)
        val submission = recordedSignSubmissions.single()
        assertEquals("POST", submission.method)
        assertEquals("LIVE_ENC_99", submission.formParams["enc"])
        assertEquals("269025030", submission.formParams["courseId"])
        assertEquals("-1", submission.formParams["latitude"])
        assertEquals("-1", submission.formParams["longitude"])
        assertNull(submission.formParams["address"])
        assertNull(submission.formParams["ifTiJiao"])
        assertEquals("-1", submission.formParams["vpProbability"])
        assertEquals("", submission.formParams["vpStrategy"])

        val locJson = ChaoxingSafeJson.parseObjectOrNull(submission.formParams["location"].orEmpty())
        assertNotNull(locJson)
        assertEquals(1, locJson!!.optInt("result"))
        assertEquals(36.007991, locJson.optDouble("latitude") ?: 0.0, COORD_EPSILON)
        assertEquals(120.13364, locJson.optDouble("longitude") ?: 0.0, COORD_EPSILON)
        assertEquals("山东省青岛市黄岛区碧波路山东科技大学", locJson.optNonBlankString("address"))
        assertNull(locJson.optObject("mockData"))

        val locResultJson = ChaoxingSafeJson.parseObjectOrNull(submission.formParams["locationResult"].orEmpty())
        assertNotNull(locResultJson)
        assertEquals(1, locResultJson!!.optInt("result"))
        assertEquals(0, locResultJson.optObject("mockData")?.optInt("strategy"))
        assertEquals(-1, locResultJson.optObject("mockData")?.optInt("probability"))
    }

    @Test
    fun `rejects qr code belonging to a different activity before calling pre sign`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9802",
            uid = "9802",
            fid = "122",
            maskedAccount = "159****5563",
            displayName = "子账号同学",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 2, ifPhoto = 0, needVcode = 0)
        recordedRequests.clear()

        val result = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(
                courseId = 2001L,
                clazzId = 1001L,
                activeId = 7001L,
                rawQrContent = "https://mobilelearn.chaoxing.com/widget/sign/e?id=9999&c=111111&enc=WRONG_AID_ENC",
            ),
        ).result

        assertTrue(result is SignExecutionResult.Rejected)
        assertTrue(recordedRequests.none { it.startsWith("/newsign/preSign") })
        assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
    }

    @Test
    fun `mobile preSign detects expired page no permission and script signstatus`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9803",
            uid = "9803",
            fid = "122",
            maskedAccount = "159****0003",
            displayName = "移动端同学",
        )
        val baseReq = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L)
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)

        currentPreSignHtml = """<h1 id="statuscontent">已过教师设置的截止时间<br/>下次早点哦</h1>"""
        recordedSignSubmissions.clear()
        val expiredOutcome = signDispatcher.dispatch(identity, baseReq)
        assertEquals(SignExecutionResult.Rejected("签到活动已结束"), expiredOutcome.result)
        assertTrue(expiredOutcome.environment?.preSignExpired == true)
        assertTrue(recordedSignSubmissions.isEmpty())

        currentPreSignHtml = "<div>校验失败，未查询到活动数据</div>"
        val noPermOutcome = signDispatcher.dispatch(identity, baseReq)
        assertTrue(noPermOutcome.result is SignExecutionResult.Rejected)
        assertTrue(noPermOutcome.environment?.preSignNoPermission == true)
        assertTrue(recordedSignSubmissions.isEmpty())

        currentPreSignHtml = "<script>var signstatus = 1;</script>"
        val signedOutcome = signDispatcher.dispatch(identity, baseReq)
        assertTrue(signedOutcome.result is SignExecutionResult.AlreadySigned)
        assertEquals(1, signedOutcome.environment?.preSignAttendStatus)
        assertTrue(recordedSignSubmissions.isEmpty())

        currentPreSignHtml = "<div class='zhuangtai'>您已签到</div>"
        val explicitSignedOutcome = signDispatcher.dispatch(identity, baseReq)
        assertTrue(explicitSignedOutcome.result is SignExecutionResult.AlreadySigned)
        assertTrue(recordedSignSubmissions.isEmpty())

        // 签退活动（activeType = 74）不得因“已签到，待签退”提前拦截
        currentActiveInfoJson = activeInfoJson(
            activeType = 74,
            otherId = 0,
            ifPhoto = 0,
            needVcode = 0,
            ifOpenAddress = 1,
        )
        currentPreSignHtml = "<div class='zhuangtai'>已签到，待签退</div>"
        val signOutReq = baseReq.copy(latitude = 36.007, longitude = 120.128, address = "J7教学楼")
        assertTrue(signDispatcher.dispatch(identity, signOutReq).result is SignExecutionResult.Success)
        assertEquals(1, recordedSignSubmissions.size)

        // 真实未签普通签到页内联脚本包含“已过教师设置的截止时间”分支文案，必须放行并正常提交
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        currentPreSignHtml = """
            <html><body>
                <div class="zactives"><div class="zactives-btn" onclick="send()"><a>签到</a></div></div>
                <script>if (res == "success2") { ${'$'}("#wz").html("已过教师设置的截止时间"); }</script>
            </body></html>
        """.trimIndent()
        recordedSignSubmissions.clear()
        val activeNormalOutcome = signDispatcher.dispatch(identity, baseReq)
        assertTrue(activeNormalOutcome.result is SignExecutionResult.Success)
        assertFalse(activeNormalOutcome.environment?.preSignExpired == true)
        assertEquals(1, recordedSignSubmissions.size)
    }

    @Test
    fun `dynamic qr warm up reuses preSign without redundant round trips and skips multi account jitter`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleDbAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleDbAccount("cx_2", isPrimary = false))
        currentActiveInfoJson = activeInfoJson(
            otherId = 2,
            ifPhoto = 0,
            needVcode = 0,
            ifOpenAddress = 1,
            ifRefreshEwm = 1,
            ewmRefreshTime = 8,
            clazzId = 2002L,
        )
        val dynamicDetail = prefetchedActiveDetail(
            clazzId = 1111L,
            signType = ChaoxingSignType.QR_CODE,
            otherId = 2,
            requiresLocation = true,
            dynamicQr = true,
            qrRefreshSeconds = 8,
        )
        val warmRequest = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L)

        recordedRequests.clear()
        batchCoordinator.warmUpForAccounts(
            targetAccountIds = listOf("cx_1", "cx_2"),
            request = warmRequest,
            prefetchedDetail = dynamicDetail,
            prefetchedDetailAccountId = "cx_1",
        )
        assertEquals(2, recordedRequests.count { it.startsWith("/newsign/preSign") })

        recordedRequests.clear()
        recordedSignSubmissions.clear()
        jitterDelaysRecorded.clear()

        val summary = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_1", "cx_2"),
            courseName = "软件工程",
            activityTitle = "动态二维码签到",
            request = warmRequest.copy(
                rawQrContent = "SIGNIN:aid=7001&source=15&Code=460377&enc=FAST_DYNAMIC_ENC",
                latitude = 36.007991,
                longitude = 120.133640,
                address = "J7教学楼",
            ),
            prefetchedDetail = dynamicDetail,
            prefetchedDetailAccountId = "cx_1",
        )

        assertEquals(2, summary.reports.size)
        assertTrue(summary.reports.all { it.result is SignExecutionResult.Success })
        // 命中预热缓存：提交阶段不再发起重复的详情和 preSign 请求，并跳过错峰延迟
        assertTrue(recordedRequests.none { it.startsWith("/v2/apis/active/getPPTActiveInfo") })
        assertTrue(recordedRequests.none { it.startsWith("/newsign/preSign") })
        assertTrue(jitterDelaysRecorded.isEmpty())
        assertEquals(2, recordedSignSubmissions.size)
        assertTrue(recordedSignSubmissions.all { it.formParams["enc"] == "FAST_DYNAMIC_ENC" })
        val records = database.signRecordDao().observeRecent().first()
        assertTrue(records.all { it.environmentSnapshot?.contains("usedWarmedPreSign=true") == true })
    }

    @Test
    fun `extracts and replays enc2 token when stuSignajax returns validate challenge`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9804",
            uid = "9804",
            fid = "100",
            maskedAccount = "138****9804",
            displayName = "验证码同学",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        currentSignAjaxResponse = "validate_ENC2_SERVER_TOKEN"
        recordedSignSubmissions.clear()

        val firstRes = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result
        assertTrue(firstRes is SignExecutionResult.RequiresCaptcha)
        assertEquals("ENC2_SERVER_TOKEN", (firstRes as SignExecutionResult.RequiresCaptcha).enc2)

        currentSignAjaxResponse = "success"
        val secondRes = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(
                courseId = 2001L,
                clazzId = 1001L,
                activeId = 7001L,
                captchaValidate = "SOLVED_VALIDATE",
                captchaEnc2 = firstRes.enc2,
            ),
        ).result
        assertTrue(secondRes is SignExecutionResult.Success)
        val retrySubmission = recordedSignSubmissions.last()
        assertEquals("SOLVED_VALIDATE", retrySubmission.formParams["validate"])
        assertEquals("ENC2_SERVER_TOKEN", retrySubmission.formParams["enc2"])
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
    fun `aborts submission when pre sign returns client or server error`() = runTest {
        val identity = SignAccountIdentity(
            accountId = "cx_9301",
            uid = "9301",
            fid = "100",
            maskedAccount = "138****9301",
            displayName = "同学丁",
        )
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        for (status in listOf(HTTP_CLIENT_ERROR, HTTP_SERVER_ERROR)) {
            preSignHttpStatus = status
            recordedRequests.clear()
            val result = signDispatcher.dispatch(
                identity,
                SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
            ).result
            assertTrue("HTTP $status 预加载失败应中止提交，实际: $result", result is SignExecutionResult.Failed)
            assertTrue(recordedRequests.none { it.startsWith("/pptSign/stuSignajax") })
        }
        preSignHttpStatus = HTTP_OK
    }

    @Test
    fun `reuses prefetched detail only for the originating account`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleDbAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleDbAccount("cx_2", isPrimary = false))
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0, clazzId = 2002L)

        // 1. 同时选择非发起账号与发起账号：仅发起账号 cx_1 复用 1111，cx_2 独立拉取 2002
        recordedRequests.clear()
        batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_2", "cx_1"),
            courseName = "软件工程",
            activityTitle = "随堂点名",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
            prefetchedDetail = prefetchedActiveDetail(clazzId = 1111L),
            prefetchedDetailAccountId = "cx_1",
        )
        val mixedPreSigns = recordedRequests.filter { it.startsWith("/newsign/preSign") }
        assertEquals(2, mixedPreSigns.size)
        assertTrue(mixedPreSigns[0].contains("classId=2002"))
        assertTrue(mixedPreSigns[1].contains("classId=1111"))

        // 2. 未勾选发起账号时，绝不把发起账号的预取详情套用到其他账号
        recordedRequests.clear()
        batchCoordinator.executeForAccounts(
            targetAccountIds = listOf("cx_2"),
            courseName = "软件工程",
            activityTitle = "随堂点名",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
            prefetchedDetail = prefetchedActiveDetail(clazzId = 1111L),
            prefetchedDetailAccountId = "cx_1",
        )
        val subOnlyPreSigns = recordedRequests.filter { it.startsWith("/newsign/preSign") }
        assertEquals(1, subOnlyPreSigns.size)
        assertTrue(subOnlyPreSigns[0].contains("classId=2002"))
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
        recordedSignSubmissions.clear()
        val codeWithLocOk = signDispatcher.dispatch(
            identity,
            baseReq.copy(signCode = "6789", latitude = 36.007, longitude = 120.128, address = "J7教学楼"),
        ).result
        assertTrue(codeWithLocOk is SignExecutionResult.Success)
        val codeSubmission = recordedSignSubmissions.single()
        assertEquals("6789", codeSubmission.formParams["signCode"])
        assertEquals("36.007000", codeSubmission.formParams["latitude"])
        assertNotNull(codeSubmission.formParams["location"])
        assertNotNull(codeSubmission.formParams["locationResult"])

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
        recordedSignSubmissions.clear()
        val signOutWithLocOk = signDispatcher.dispatch(
            identity,
            baseReq.copy(latitude = 36.007, longitude = 120.128, address = "J7教学楼"),
        ).result
        assertTrue(signOutWithLocOk is SignExecutionResult.Success)
        val signOutSubmission = recordedSignSubmissions.single()
        assertEquals("36.007000", signOutSubmission.formParams["latitude"])
        assertEquals("1", signOutSubmission.formParams["ifTiJiao"])
        assertNotNull(signOutSubmission.formParams["locationResult"])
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

        // 4. 协同签到时每个账号均在 stuSignajax 表单中提交各自绑定的 deviceCode
        recordedRequests.clear()
        recordedSignSubmissions.clear()
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        val summary = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf(primaryBound.account.accountId, imported.account.accountId),
            courseName = "计算机网络",
            activityTitle = "课堂签到",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        )
        assertTrue(summary.reports.all { it.result is SignExecutionResult.Success })
        assertTrue(recordedSignSubmissions.any { it.formParams["deviceCode"] == primaryBound.account.deviceCode })
        assertTrue(recordedSignSubmissions.any { it.formParams["deviceCode"] == "OWNER_UNIFIED_DC_888" })
    }

    @Test
    fun `separates passport accountId from puid for photo upload and stuSignajax`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        // 模拟超星账号：Passport uid = 800000001，泛雅 puid / Cookie UID = 900000001
        forcedLoginUid = 800000001L
        forcedProfilePuid = 900000001L
        val bound = accountManager.bindWithPassword("13800000001", "pwd_split") as AccountBindResult.Bound
        assertEquals("cx_800000001", bound.account.accountId)
        assertEquals("900000001", bound.account.uid)

        // 拍照签到上传必须携带真实业务 puid（900000001），并按 Cookie UID 纠偏
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 1, needVcode = 0)
        recordedPanUploadPuid = null
        recordedSignSubmissions.clear()
        val photoSummary = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf(bound.account.accountId),
            courseName = "数据结构",
            activityTitle = "课堂拍照",
            request = SignExecutionRequest(
                courseId = 2001L,
                clazzId = 1001L,
                activeId = 7001L,
                photoBytes = byteArrayOf(1, 2, 3, 4),
            ),
        )
        assertTrue(photoSummary.reports.single().result is SignExecutionResult.Success)
        assertEquals("900000001", recordedPanUploadPuid)
        assertEquals("900000001", recordedSignSubmissions.single().formParams["uid"])

        forcedLoginUid = null
        forcedProfilePuid = null
    }

    @Test
    fun `forwards checkSignCode lock hint uses sign captchaId and guards self duplicate device`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        val identity = SignAccountIdentity(
            accountId = "cx_9801",
            uid = "9801",
            fid = "122",
            maskedAccount = "157****9801",
            displayName = "测试同学",
        )

        // 1. 签到码前置校验失败应透传服务端剩余次数与锁定文案
        currentActiveInfoJson = activeInfoJson(otherId = 5, ifPhoto = 0, needVcode = 0)
        currentCheckSignCodeBody =
            """{"result":0,"errorMsg":"验证失败！还剩4次签到机会，累计错误5次后锁定签到1小时"}"""
        val codeRes = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L, signCode = "9999"),
        ).result
        assertTrue(codeRes is SignExecutionResult.Rejected)
        assertTrue((codeRes as SignExecutionResult.Rejected).message.contains("还剩4次"))

        // 2. 触发行为验证码时应携带签到专用 SIGN_CAPTCHA_ID
        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 1)
        val captchaRes = signDispatcher.dispatch(
            identity,
            SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        ).result
        assertTrue(captchaRes is SignExecutionResult.RequiresCaptcha)
        assertEquals(
            ChaoxingEndpointConfig.SIGN_CAPTCHA_ID,
            (captchaRes as SignExecutionResult.RequiresCaptcha).captchaId,
        )

        // 3. stuSignajax 返回“同一设备不允许重复签到”时：若 getAttendInfo 已签，直接判 AlreadySigned 且保留统一设备码
        forcedLoginUid = 800000002L
        forcedProfilePuid = 900000002L
        val subUrl = ChaoxingSharedAccountCodec.encodeShareUrl(
            ChaoxingSharedAccountPayload(
                accountInput = "13800000002",
                encryptedPassword = ChaoxingLoginCipher.encrypt("pwd_sub"),
                deviceCode = "SHARED_UNIFIED_DC",
            ),
        )
        val subBound = accountManager.importFromSharedText(subUrl) as AccountBindResult.Bound
        assertTrue(subBound.account.isUnifiedDeviceCode)

        currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 0, needVcode = 0)
        currentSignAjaxResponse = "同一设备不允许重复签到"
        currentAttendInfoBody = """{"result":1,"data":{"id":901,"activeId":7001,"status":1}}"""
        val alreadySignedBatch = batchCoordinator.executeForAccounts(
            targetAccountIds = listOf(subBound.account.accountId),
            courseName = "数据结构",
            activityTitle = "课堂签到",
            request = SignExecutionRequest(courseId = 2001L, clazzId = 1001L, activeId = 7001L),
        )
        assertTrue(alreadySignedBatch.reports.single().result is SignExecutionResult.AlreadySigned)
        val subAfter = database.accountDao().getById(subBound.account.accountId)!!
        assertTrue(subAfter.isUnifiedDeviceCode)
        assertEquals("SHARED_UNIFIED_DC", subAfter.deviceCode)

        forcedLoginUid = null
        forcedProfilePuid = null
        currentCheckSignCodeBody = "{\"result\":1}"
        currentSignAjaxResponse = "success"
        currentAttendInfoBody = """{"result":1,"data":{"id":null,"activeId":7001,"status":0}}"""
    }

    @Test
    fun `photo sign injects unique jpeg payload per account carries client ua and repairs pan auth failure`() =
        runTest {
            licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
            val boundA = accountManager.bindWithPassword("13800001001", "pwd_a") as AccountBindResult.Bound
            val boundB = accountManager.bindWithPassword("13800001002", "pwd_b") as AccountBindResult.Bound
            val coordinatorWithBridge = MultiAccountSignCoordinator(
                accountDao = database.accountDao(),
                signRecordDao = database.signRecordDao(),
                strategyDispatcher = signDispatcher,
                rateLimitCoordinator = ChaoxingRateLimitCoordinator(
                    globalLimiter = TokenBucketRateLimiter(
                        capacity = RATE_LIMIT_CAPACITY,
                        refillTokens = RATE_LIMIT_CAPACITY,
                        refillPeriodMs = RATE_LIMIT_PERIOD_MS,
                        timeProvider = TimeProvider { FIXED_NOW_MS },
                    ),
                    jitterStrategy = JitterStrategy { _, _ -> 0L },
                    delayFn = {},
                ),
                licenseCoordinator = licenseCoordinatorWithEngine(licenseEngine),
                timeProvider = TimeProvider { FIXED_NOW_MS },
                sessionBridge = accountManager,
            )

            currentActiveInfoJson = activeInfoJson(otherId = 0, ifPhoto = 1, needVcode = 0)
            recordedPanUploadBodies.clear()
            recordedUserAgents.clear()
            recordedSignSubmissions.clear()
            failNextPanUploadWithAuthError = true

            val sampleJpeg = byteArrayOf(
                0xFF.toByte(),
                0xD8.toByte(),
                0xFF.toByte(),
                0xE0.toByte(),
                0x00,
                0x04,
                0x4A,
                0x46,
                0xFF.toByte(),
                0xD9.toByte(),
            )

            val summary = coordinatorWithBridge.executeForAccounts(
                targetAccountIds = listOf(boundA.account.accountId, boundB.account.accountId),
                courseName = "计算机网络",
                activityTitle = "普通拍照签到",
                request = SignExecutionRequest(
                    courseId = 2001L,
                    clazzId = 1001L,
                    activeId = 7001L,
                    photoBytes = sampleJpeg,
                    photoFileName = "sign_photo.jpg",
                ),
            )

            assertEquals(2, summary.reports.size)
            assertTrue(
                "首个账号云盘 token 失效自动重登重试后两个账号均应成功，实际: ${summary.reports}",
                summary.reports.all { it.result is SignExecutionResult.Success },
            )
            // 首次失败 + 重试成功 + 第二个账号成功 = 3 次上传请求，且每次上传的 multipart 字节互不相同（独立 JPEG 哈希）
            assertEquals(3, recordedPanUploadBodies.size)
            assertFalse(recordedPanUploadBodies[1].contentEquals(recordedPanUploadBodies[2]))
            val tokenUas = recordedUserAgents.filter { it.first.startsWith("/api/token/uservalid") }.map { it.second }
            val uploadUas = recordedUserAgents.filter { it.first.startsWith("/upload") }.map { it.second }
            assertTrue(tokenUas.all { it.contains("ChaoXingStudy") })
            assertTrue(uploadUas.all { it.contains("ChaoXingStudy") })
            assertEquals(2, recordedSignSubmissions.size)
            assertTrue(recordedSignSubmissions.all { it.formParams["objectId"] == "obj_photo_99" })
        }

    private fun licenseCoordinatorWithEngine(engine: FakeLicenseEngine): LicenseCoordinator =
        LicenseCoordinator(engine, TimeProvider { FIXED_NOW_MS })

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
                        MockResponse.Builder().code(HTTP_OK).body(currentCheckSignCodeBody).build()

                    path.startsWith("/v2/apis/sign/getAttendInfo") ->
                        MockResponse.Builder().code(HTTP_OK).body(currentAttendInfoBody).build()

                    path.startsWith("/api/token/uservalid") ->
                        MockResponse.Builder().code(HTTP_OK).body("{\"result\":true,\"_token\":\"tok_123\"}").build()

                    path.startsWith("/upload") -> {
                        val rawBytes = request.body?.toByteArray() ?: ByteArray(0)
                        recordedPanUploadBodies += rawBytes
                        val body = rawBytes.toString(StandardCharsets.UTF_8)
                        recordedPanUploadPuid = Regex("name=\"puid\"\\r?\\n\\r?\\n([^\\r\\n]+)")
                            .find(body)?.groupValues?.getOrNull(1)
                        if (failNextPanUploadWithAuthError) {
                            failNextPanUploadWithAuthError = false
                            val authErrBody =
                                "{\"result\":false,\"code\":-10,\"newCode\":200013,\"msg\":\"错误的_token值：tok_123\"}"
                            MockResponse.Builder()
                                .code(HTTP_OK)
                                .body(authErrBody)
                                .build()
                        } else {
                            MockResponse.Builder()
                                .code(HTTP_OK)
                                .body("{\"result\":true,\"objectId\":\"obj_photo_99\"}")
                                .build()
                        }
                    }

                    path.startsWith("/pptSign/stuSignajax") -> {
                        recordedSignSubmissions += RecordedSignSubmission(
                            method = request.method,
                            target = request.target,
                            contentType = request.headers["Content-Type"].orEmpty(),
                            userAgent = request.headers["User-Agent"].orEmpty(),
                            referer = request.headers["Referer"].orEmpty(),
                            origin = request.headers["Origin"].orEmpty(),
                            requestedWith = request.headers["X-Requested-With"].orEmpty(),
                            formParams = parseFormBody(request.body?.utf8().orEmpty()),
                        )
                        MockResponse.Builder().code(HTTP_OK).body(currentSignAjaxResponse).build()
                    }

                    else -> MockResponse.Builder().code(HTTP_OK).body("{\"result\":1}").build()
                }
            }
        }
    }

    private fun handleMockLogin(request: RecordedRequest): MockResponse {
        val body = request.body?.utf8().orEmpty()
        val uidSuffix = body.hashCode().toUInt().toString().take(4)
        val uid = forcedProfilePuid ?: forcedLoginUid ?: "90$uidSuffix".toLong()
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
        val puid = forcedProfilePuid ?: uid
        val payload = """
            {
              "result": 1,
              "msg": {
                "uid": $uid,
                "puid": $puid,
                "fid": $profileFid,
                "name": "示例用户$uid",
                "phone": "13800138000",
                "schoolname": "示例高校"
              }
            }
        """.trimIndent()
        return MockResponse.Builder().code(HTTP_OK).body(payload).build()
    }

    private fun parseFormBody(body: String): Map<String, String> {
        if (body.isBlank()) {
            return emptyMap()
        }
        val params = LinkedHashMap<String, String>()
        body.split('&').forEach { segment ->
            val index = segment.indexOf('=')
            if (index > 0) {
                val key = URLDecoder.decode(segment.substring(0, index), StandardCharsets.UTF_8)
                val value = URLDecoder.decode(segment.substring(index + 1), StandardCharsets.UTF_8)
                params[key] = value
            }
        }
        return params
    }

    private fun activeInfoJson(
        activeType: Int = 2,
        otherId: Int,
        ifPhoto: Int,
        needVcode: Int,
        ifOpenAddress: Int = if (otherId == 4) 1 else 0,
        ifRefreshEwm: Int = 0,
        ewmRefreshTime: Int = 0,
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
            "ifrefreshewm": $ifRefreshEwm,
            "ewmRefreshTime": $ewmRefreshTime,
            "starttime": 1700000000000
          }
        }
    """.trimIndent()

    private fun prefetchedActiveDetail(
        clazzId: Long,
        signType: ChaoxingSignType = ChaoxingSignType.NORMAL,
        otherId: Int = 0,
        requiresLocation: Boolean = false,
        dynamicQr: Boolean = false,
        qrRefreshSeconds: Int = 0,
    ): ChaoxingActiveDetail = ChaoxingActiveDetail(
        activeId = 7001L,
        clazzId = clazzId,
        title = "课堂签到",
        activeType = 2,
        otherId = otherId,
        signType = signType,
        isSignOut = false,
        activityStatus = ChaoxingActivityStatus.IN_PROGRESS,
        requiresPhoto = false,
        requiresLocation = requiresLocation,
        requiresCaptcha = false,
        dynamicQr = dynamicQr,
        qrRefreshSeconds = qrRefreshSeconds,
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
        private const val COORD_EPSILON = 1e-6
    }
}
