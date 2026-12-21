package io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.cash.turbine.test
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.AccessDecision
import io.github.onprs.universitytoolbox.core.license.api.AccessDenialReason
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseEngine
import io.github.onprs.universitytoolbox.core.license.api.LicenseEntitlement
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.license.api.LockReason
import io.github.onprs.universitytoolbox.core.scanner.BarcodeScanResult
import io.github.onprs.universitytoolbox.core.scanner.BarcodeScanner
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.core.update.UpdateManifest
import io.github.onprs.universitytoolbox.feature.chaoxing.api.CHAOXING_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingNavKey
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingCredentialCipher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingDatabase
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingAuthRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHtmlParser
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHttpExecutor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingUserSignStatus
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountSessionInterceptor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.InMemoryAccountCookieStorage
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.AccountBindResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.ChaoxingAccountManager
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.MultiAccountSignCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.ChaoxingLocationService
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.GeoPoint
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.ResolvedPlace
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.JitterStrategy
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.TokenBucketRateLimiter
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.NormalSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.PhotoSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.QrCodeSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignMissingField
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.screen.SignPhotoDecodeResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ChaoxingViewModelsTest {
    private lateinit var testDispatcher: CoroutineDispatcher
    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var database: ChaoxingDatabase
    private lateinit var licenseEngine: TestLicenseEngine
    private lateinit var governanceRepo: TestGovernanceRepository
    private lateinit var accountManager: ChaoxingAccountManager
    private lateinit var authRemote: ChaoxingAuthRemoteDataSource
    private lateinit var remote: ChaoxingRemoteDataSource
    private lateinit var signCoordinator: MultiAccountSignCoordinator
    private lateinit var licenseCoordinator: LicenseCoordinator

    private var activeInfoNeedsCaptcha = false
    private var expireNextCourseFetch = false
    private var expireNextActivitiesFetch = false
    private var expireNextDetailFetch = false

    private val dummyScanner = object : BarcodeScanner {
        override suspend fun scanImageUri(uri: Uri): AppResult<List<BarcodeScanResult>> = AppResult.Success(emptyList())

        override suspend fun scanBitmap(bitmap: Bitmap): AppResult<List<BarcodeScanResult>> =
            AppResult.Success(emptyList())
    }

    @Before
    fun setUp() {
        testDispatcher = UnconfinedTestDispatcher()
        val testDispatcherProvider = object : DispatcherProvider {
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
            override val main: CoroutineDispatcher = testDispatcher
            override val mainImmediate: CoroutineDispatcher = testDispatcher
        }
        Dispatchers.setMain(testDispatcher)
        server = MockWebServer()
        server.start()
        configureServer()

        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ChaoxingDatabase::class.java,
        )
            .allowMainThreadQueries()
            .setQueryExecutor { command -> command.run() }
            .setTransactionExecutor { command -> command.run() }
            .build()

        licenseEngine = TestLicenseEngine()
        governanceRepo = TestGovernanceRepository()
        licenseCoordinator = LicenseCoordinator(licenseEngine, TimeProvider { FIXED_NOW_MS })
        val cookieVault = AccountCookieVault(InMemoryAccountCookieStorage())
        okHttpClient = OkHttpClient.Builder()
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
        val executor = ChaoxingHttpExecutor(okHttpClient)
        val htmlParser = ChaoxingHtmlParser()
        authRemote = ChaoxingAuthRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpoints,
            dispatchers = testDispatcherProvider,
        )
        remote = ChaoxingRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpoints,
            dispatchers = testDispatcherProvider,
        )
        initCoordinators(cookieVault)
    }

    private fun initCoordinators(cookieVault: AccountCookieVault) {
        val dummyCipher = object : ChaoxingCredentialCipher {
            override suspend fun encrypt(plainText: String, associatedData: String): String = plainText

            override suspend fun decrypt(cipherTextBase64: String, associatedData: String): String = cipherTextBase64
        }
        accountManager = ChaoxingAccountManager(
            accountDao = database.accountDao(),
            courseDao = database.courseDao(),
            authRemoteDataSource = authRemote,
            remoteDataSource = remote,
            cookieVault = cookieVault,
            credentialCipher = dummyCipher,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
        val dispatcher = SignStrategyDispatcher(
            remoteDataSource = remote,
            handlers = setOf(
                NormalSignActionHandler(remote),
                PhotoSignActionHandler(remote),
                QrCodeSignActionHandler(remote),
            ),
        )
        val limiter = ChaoxingRateLimitCoordinator(
            globalLimiter = TokenBucketRateLimiter(CAPACITY, CAPACITY, PERIOD_MS, TimeProvider { FIXED_NOW_MS }),
            jitterStrategy = JitterStrategy { _, _ -> 0L },
            delayFn = {},
        )
        signCoordinator = MultiAccountSignCoordinator(
            accountDao = database.accountDao(),
            signRecordDao = database.signRecordDao(),
            strategyDispatcher = dispatcher,
            rateLimitCoordinator = limiter,
            licenseCoordinator = licenseCoordinator,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
    }

    @After
    fun tearDown() {
        okHttpClient.dispatcher.cancelAll()
        okHttpClient.dispatcher.executorService.shutdown()
        Dispatchers.resetMain()
        server.close()
        database.close()
    }

    @Test
    fun `dashboard viewModel reacts to license tier and remote kill switch`() = runTest {
        val viewModel = ChaoxingDashboardViewModel(accountManager, licenseCoordinator, governanceRepo)

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.accessDecision is AccessDecision.Denied)

            licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
            val unlocked = awaitItem()
            assertTrue(unlocked.accessDecision is AccessDecision.Granted)

            governanceRepo.applyManifest(
                UpdateManifest(
                    latestVersionCode = 1,
                    latestVersionName = "1.0.0",
                    apkUrl = "https://localhost/app.apk",
                    sha256 = "0000",
                    disabledTools = mapOf(CHAOXING_TOOL_ID to "临时维护"),
                ),
            )
            val disabled = awaitItem()
            assertTrue(disabled.isRemoteDisabled)
            assertEquals(
                AccessDecision.Denied(AccessDenialReason.RemotelyDisabled),
                disabled.accessDecision,
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `accounts viewModel tracks quota limits and filters bound accounts`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))
        val viewModel = ChaoxingAccountsViewModel(accountManager, authRemote, licenseCoordinator, dummyScanner)

        val primaryLoaded = viewModel.uiState.first { it.accounts.size == 1 }
        assertTrue(primaryLoaded.canBindMore)
        assertEquals(0, primaryLoaded.currentSubAccounts)

        database.accountDao().upsert(sampleAccount("cx_2", isPrimary = false))
        val subLoaded = viewModel.uiState.first { it.accounts.size == 2 }
        assertFalse(subLoaded.canBindMore)
        assertEquals(1, subLoaded.currentSubAccounts)
    }

    @Test
    fun `sign execution viewModel parses qr payload and handles captcha suspended flow`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))
        activeInfoNeedsCaptcha = true

        val viewModel = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution("cx_1", 2001L, 1001L, 7001L),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = signCoordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = dummyScanner,
            locationService = FakeLocationService(),
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        val detailLoaded = viewModel.uiState.first { it.detail != null }
        assertNotNull(detailLoaded.detail)
        viewModel.onBarcodeScanned("SIGNIN:aid=7001&source=15&Code=K1&enc=ENC_FROM_SCANNER")
        assertEquals("ENC_FROM_SCANNER", viewModel.uiState.value.parsedQrEnc)

        viewModel.executeSign(courseName = "数据结构")
        val captchaState = viewModel.uiState.first { !it.isExecuting && it.pendingCaptchaId != null }
        assertNotNull(captchaState.pendingCaptchaId)

        viewModel.updateCaptchaValidate("captcha_validate_ticket")
        viewModel.executeSign(courseName = "数据结构")
        val completedState = viewModel.uiState.first { !it.isExecuting && it.batchSummary != null }
        val firstReport = completedState.batchSummary?.reports?.firstOrNull()
        assertTrue(firstReport?.result is SignExecutionResult.Success)
    }

    @Test
    fun `dynamic qr defaults to auto submit on scan and blocks mismatched activity qr`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))
        database.accountDao().upsert(sampleAccount("cx_2", isPrimary = false))

        val viewModel = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution("cx_1", 2001L, 1001L, 7003L),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = signCoordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = dummyScanner,
            locationService = FakeLocationService(),
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        val loaded = viewModel.uiState.first { it.detail != null }
        assertTrue(loaded.autoSubmitOnQrScan)

        // 1. 扫到其他活动的二维码应拦截提示，不发起提交
        viewModel.onBarcodeScanned("SIGNIN:aid=9999&source=15&Code=K9&enc=WRONG_ENC")
        assertEquals(null, viewModel.uiState.value.parsedQrEnc)
        assertEquals(null, viewModel.uiState.value.batchSummary)
        assertTrue(viewModel.uiState.value.inputHintMessage?.contains("不属于当前签到活动") == true)

        // 2. 填好位置并勾选子账号后，扫到正确动态码应立即自动提交并成功
        viewModel.updateLocation("36.007991", "120.133640", "山东科技大学J7")
        viewModel.toggleAccountSelection("cx_2")
        viewModel.setScannerSheetOpen(true)
        viewModel.onBarcodeScanned("SIGNIN:aid=7003&source=15&Code=460377&enc=LIVE_QR_ENC-1797487333")
        val done = viewModel.uiState.first { !it.isExecuting && it.batchSummary != null }
        assertEquals("LIVE_QR_ENC", done.parsedQrEnc)
        assertEquals(2, done.batchSummary?.reports?.size)
        assertTrue(done.batchSummary?.reports?.all { it.result is SignExecutionResult.Success } == true)
    }

    @Test
    fun `first account login emits navigate event and dashboard auto syncs empty courses`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 2)
        val accountsVm = ChaoxingAccountsViewModel(accountManager, authRemote, licenseCoordinator, dummyScanner)

        accountsVm.events.test {
            accountsVm.updateAccountInput("13800138001")
            accountsVm.updatePasswordInput("pass123")
            accountsVm.submitPasswordLogin()
            val firstEvent = awaitItem()
            assertEquals(ChaoxingAccountsUiEvent.FirstAccountBound("cx_9001"), firstEvent)
            accountsVm.uiState.first { !it.isSubmittingLogin && it.accounts.size == 1 }

            // 绑定第二个账号时不应再次发出首个账号导航事件，须等待异步登录落库完成后断言
            accountsVm.updateAccountInput("13800138002")
            accountsVm.updatePasswordInput("pass456")
            accountsVm.submitPasswordLogin()
            accountsVm.uiState.first { !it.isSubmittingLogin && it.accounts.size == 2 }
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }

        val dashboardVm = ChaoxingDashboardViewModel(accountManager, licenseCoordinator, governanceRepo)
        val syncedState = dashboardVm.uiState.first { !it.isLoadingCourses && it.courses.isNotEmpty() }
        assertEquals("自动同步示例课程", syncedState.courses.first().name)
    }

    @Test
    fun `location sign supports preset saving selection map picking and current device location`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))

        val viewModel = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution("cx_1", 2001L, 1001L, 7002L),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = signCoordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = dummyScanner,
            locationService = FakeLocationService(),
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        viewModel.uiState.first { it.detail != null }
        // 活动未公开坐标时调用 applyTargetCourseLocation 应引导打开预设坐标面板
        viewModel.applyTargetCourseLocation()
        assertTrue(viewModel.uiState.value.isPresetSheetOpen)

        // 保存预设并填入
        viewModel.savePresetLocation("三教201", 40.008500, 116.332100, "海淀区第三教学楼")
        val afterPresetSaved = viewModel.uiState.first { it.presetLocations.isNotEmpty() }
        assertEquals("40.008500", afterPresetSaved.latitudeInput)
        assertEquals("116.332100", afterPresetSaved.longitudeInput)

        // 从地图选点确认回填
        viewModel.confirmMapSelection(GeoPoint(40.012345, 116.345678), "东区操场")
        assertEquals("40.012345", viewModel.uiState.value.latitudeInput)
        assertEquals("东区操场", viewModel.uiState.value.addressInput)

        // 重新应用预设地点
        viewModel.applyPresetLocation(afterPresetSaved.presetLocations.first())
        assertEquals("40.008500", viewModel.uiState.value.latitudeInput)
        assertEquals("海淀区第三教学楼", viewModel.uiState.value.addressInput)

        // 设备当前定位回填及地图重复点击回正单调序号递增验证
        viewModel.useCurrentDeviceLocation(jumpInMap = true)
        assertEquals("36.007064", viewModel.uiState.value.latitudeInput)
        assertEquals("120.128667", viewModel.uiState.value.longitudeInput)
        val firstSeq = viewModel.uiState.value.mapJumpCommand?.sequence
        assertEquals(1L, firstSeq)

        viewModel.useCurrentDeviceLocation(jumpInMap = true)
        assertEquals(2L, viewModel.uiState.value.mapJumpCommand?.sequence)
    }

    @Test
    fun `activities viewModel enriches real attendance status from getAttendInfo instead of fake userStatus`() =
        runTest {
            database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))
            val activitiesVm = ChaoxingActivitiesViewModel(
                route = ChaoxingNavKey.CourseActivities(
                    accountId = "cx_1",
                    courseId = 2001L,
                    clazzId = 1001L,
                    cpi = 3001L,
                    courseName = "面向对象程序设计",
                ),
                accountDao = database.accountDao(),
                remoteDataSource = remote,
                timeProvider = TimeProvider { FIXED_NOW_MS },
            )
            val loaded = activitiesVm.uiState.first { !it.isLoading && it.activities.isNotEmpty() }
            assertEquals(3, loaded.activities.size)
            assertEquals(ChaoxingUserSignStatus.UNSIGNED, loaded.activities[0].userStatus)
            assertEquals(ChaoxingUserSignStatus.ABSENT, loaded.activities[1].userStatus)
            assertEquals(ChaoxingUserSignStatus.SIGNED, loaded.activities[2].userStatus)
        }

    @Test
    fun `courses activities and sign detail transparently repair expired session via stored credentials`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        val bound = accountManager.bindWithPassword("13800138000", "secret_pwd")
        assertTrue(bound is AccountBindResult.Bound)
        val accountId = (bound as AccountBindResult.Bound).account.accountId

        // 1. 课程刷新首次遇到会话过期，自动重连并重试成功
        expireNextCourseFetch = true
        val refreshedCourses = accountManager.refreshCourses(accountId)
        assertTrue("课程刷新应透明修复过期会话，实际: $refreshedCourses", refreshedCourses is AppResult.Success)
        assertEquals(ChaoxingAccountManager.SESSION_ACTIVE, database.accountDao().getById(accountId)?.sessionStatus)

        // 2. 活动列表首次遇到 302 登录重定向，自动重连并加载成功，无红色报错横幅
        expireNextActivitiesFetch = true
        val activitiesVm = ChaoxingActivitiesViewModel(
            route = ChaoxingNavKey.CourseActivities(
                accountId = accountId,
                courseId = 2001L,
                clazzId = 1001L,
                cpi = 3001L,
                courseName = "面向对象程序设计（Java）",
            ),
            accountDao = database.accountDao(),
            remoteDataSource = remote,
            timeProvider = TimeProvider { FIXED_NOW_MS },
            sessionBridge = accountManager,
        )
        val loadedActivities = activitiesVm.uiState.first { !it.isLoading && it.activities.isNotEmpty() }
        assertEquals(null, loadedActivities.errorMessage)
        assertEquals(3, loadedActivities.activities.size)

        // 3. 签到详情首次遇到 302 登录重定向，自动重连并拉取详情成功
        expireNextDetailFetch = true
        val detailVm = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution(accountId, 2001L, 1001L, 7002L),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = signCoordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = dummyScanner,
            locationService = FakeLocationService(),
            timeProvider = TimeProvider { FIXED_NOW_MS },
            sessionBridge = accountManager,
        )
        val loadedDetail = detailVm.uiState.first { !it.isLoadingDetail && it.detail != null }
        assertEquals(null, loadedDetail.loadError)
        assertEquals(7002L, loadedDetail.detail?.activeId)
    }

    @Test
    fun `photo normal sign loads image via viewModel executes upload and surfaces decode errors cleanly`() = runTest {
        licenseEngine.setUnlocked(LicenseTier.STANDARD, maxSubAccounts = 1)
        database.accountDao().upsert(sampleAccount("cx_1", isPrimary = true))

        val viewModel = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution("cx_1", 2001L, 1001L, 7004L, "计算机网络"),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = signCoordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = dummyScanner,
            locationService = FakeLocationService(),
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )

        val loaded = viewModel.uiState.first { it.detail != null }
        assertTrue(loaded.detail!!.requiresPhoto)

        // 1. 读图失败时展示明确原因且不置入照片
        viewModel.loadPhoto { SignPhotoDecodeResult.Failure("无法打开所选照片，请检查相册权限或重新选择") }
        val failedState = viewModel.uiState.first { !it.isProcessingPhoto && it.inputHintMessage != null }
        assertEquals("无法打开所选照片，请检查相册权限或重新选择", failedState.inputHintMessage)
        assertEquals(null, failedState.photo)

        // 2. 读图成功后置入照片并成功完成带图片的普通签到
        val validJpeg = byteArrayOf(
            0xFF.toByte(),
            0xD8.toByte(),
            0xFF.toByte(),
            0xE0.toByte(),
            0x00,
            0x02,
            0xFF.toByte(),
            0xD9.toByte(),
        )
        viewModel.loadPhoto { SignPhotoDecodeResult.Success(validJpeg, 800, 600) }
        val photoReady = viewModel.uiState.first { !it.isProcessingPhoto && it.photo != null }
        assertEquals(null, photoReady.inputHintMessage)

        viewModel.executeSign(courseName = "计算机网络")
        val signedState = viewModel.uiState.first { !it.isExecuting && it.batchSummary != null }
        assertTrue(signedState.batchSummary?.reports?.single()?.result is SignExecutionResult.Success)

        // 3. 清除照片后提交应准确提示缺少照片
        viewModel.clearPhoto()
        assertEquals(null, viewModel.uiState.value.photo)
        viewModel.executeSign(courseName = "计算机网络")
        val missingState = viewModel.uiState.first {
            !it.isExecuting && it.batchSummary?.reports?.single()?.result is SignExecutionResult.RequiresExtraInput
        }
        val missing = missingState.batchSummary!!.reports.single().result as SignExecutionResult.RequiresExtraInput
        assertEquals(SignMissingField.PHOTO_IMAGE, missing.missingField)
    }

    private fun configureServer() {
        var nextUid = 9001L
        val uidByCredential = HashMap<String, Long>()

        /** 同一份登录表单始终映射到同一超星 uid，保证重登不会漂移到其他身份。 */
        fun uidForLoginBody(request: RecordedRequest): Long =
            uidByCredential.getOrPut(request.body?.utf8().orEmpty()) { nextUid++ }

        fun uidFromCookie(request: RecordedRequest): Long =
            Regex("""UID=(\d+)""").find(request.headers["Cookie"].orEmpty())
                ?.groupValues?.get(1)?.toLongOrNull() ?: nextUid++

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.startsWith("/fanyalogin") -> mockFanyaLoginResponse(uidForLoginBody(request))
                request.target.startsWith("/apis/login/userLogin4Uname.do") ->
                    mockUserLoginResponse(uidFromCookie(request))
                request.target.startsWith("/mycourse/backclazzdata") -> {
                    if (expireNextCourseFetch) {
                        expireNextCourseFetch = false
                        MockResponse.Builder()
                            .code(HTTP_OK)
                            .body("""{"result":0,"msg":"请重新登录","errorMsg":"请重新登录"}""")
                            .build()
                    } else {
                        mockCourseListResponse()
                    }
                }
                request.target.startsWith("/v2/apis/active/getPPTActiveInfo") -> {
                    if (expireNextDetailFetch) {
                        expireNextDetailFetch = false
                        mockPassportRedirect()
                    } else {
                        mockActiveInfoResponse(request)
                    }
                }
                request.target.startsWith("/v2/apis/active/student/activelist") -> {
                    if (expireNextActivitiesFetch) {
                        expireNextActivitiesFetch = false
                        mockPassportRedirect()
                    } else {
                        mockActiveListResponse()
                    }
                }
                request.target.startsWith("/v2/apis/sign/getAttendInfo") -> mockAttendInfoResponse(request)
                request.target.startsWith("/api/token/uservalid") ->
                    MockResponse.Builder().code(HTTP_OK).body("""{"result":true,"_token":"vm_tok_1"}""").build()
                request.target.startsWith("/upload") ->
                    MockResponse.Builder().code(HTTP_OK).body("""{"result":true,"objectId":"vm_obj_1"}""").build()
                request.target.startsWith("/newsign/preSign") ->
                    MockResponse.Builder().code(HTTP_OK).body("<div class='zhuangtai'>进行中</div>").build()
                request.target.startsWith("/pptSign/stuSignajax") ->
                    MockResponse.Builder().code(HTTP_OK).body("success").build()
                else -> MockResponse.Builder().code(HTTP_OK).body("{\"result\":1}").build()
            }
        }
    }

    private fun mockPassportRedirect(): MockResponse = MockResponse.Builder()
        .code(HTTP_FOUND)
        .addHeader("Location", "https://passport2.chaoxing.com/mlogin?newversion=true")
        .body("")
        .build()

    private fun mockFanyaLoginResponse(uid: Long): MockResponse = MockResponse.Builder()
        .code(HTTP_OK)
        .addHeader("Set-Cookie", "UID=$uid; Domain=.localhost; Path=/")
        .addHeader("Set-Cookie", "_d=1700; Domain=.localhost; Path=/")
        .addHeader("Set-Cookie", "vc3=vc_tok; Domain=.localhost; Path=/")
        .addHeader("Set-Cookie", "uf=uf_tok; Domain=.localhost; Path=/")
        .body("{\"status\":true}")
        .build()

    private fun mockUserLoginResponse(uid: Long): MockResponse = MockResponse.Builder()
        .code(HTTP_OK)
        .body(
            """
            {"result":1,"msg":{"uid":$uid,"fid":100,"name":"测试用户$uid","phone":"13800138000","schoolname":"示例大学"}}
            """.trimIndent(),
        )
        .build()

    private fun mockCourseListResponse(): MockResponse = MockResponse.Builder()
        .code(HTTP_OK)
        .body(
            """
            {
              "result": 1,
              "channelList": [
                {
                  "cataName": "课程",
                  "key": 1001,
                  "cpi": 3001,
                  "content": {
                    "id": 1001,
                    "cpi": 3001,
                    "name": "1班",
                    "course": {
                      "data": [{"id": 2001, "name": "自动同步示例课程", "teacherfactor": "张老师"}]
                    }
                  }
                }
              ]
            }
            """.trimIndent(),
        )
        .build()

    private fun mockActiveInfoResponse(request: RecordedRequest): MockResponse {
        val spec = when {
            request.target.contains("7002") -> MockActiveSpec(7002, "位置签到", otherId = 4, openAddr = 1)
            request.target.contains("7003") ->
                MockActiveSpec(7003, "动态二维码位置签到", otherId = 2, openAddr = 1, refreshEwm = 1, refreshSec = 8)
            request.target.contains("7004") ->
                MockActiveSpec(7004, "带图片的普通签到", otherId = 0, ifPhoto = 1)
            else -> MockActiveSpec(
                7001,
                "课堂二维码签到",
                otherId = 2,
                needVcode = if (activeInfoNeedsCaptcha) 1 else 0,
            )
        }
        return MockResponse.Builder()
            .code(HTTP_OK)
            .body(
                """
                {
                  "result": 1,
                  "data": {
                    "id": ${spec.id},
                    "clazzid": 1001,
                    "name": "${spec.title}",
                    "activeType": 2,
                    "otherId": ${spec.otherId},
                    "status": 1,
                    "ifphoto": ${spec.ifPhoto},
                    "ifopenAddress": ${spec.openAddr},
                    "ifrefreshewm": ${spec.refreshEwm},
                    "ewmRefreshTime": ${spec.refreshSec},
                    "locationText": "第三教学楼",
                    "ifNeedVCode": ${spec.needVcode},
                    "starttime": 1700000000000
                  }
                }
                """.trimIndent(),
            )
            .build()
    }

    private data class MockActiveSpec(
        val id: Int,
        val title: String,
        val otherId: Int,
        val ifPhoto: Int = 0,
        val openAddr: Int = 0,
        val refreshEwm: Int = 0,
        val refreshSec: Int = 0,
        val needVcode: Int = 0,
    )

    private fun mockActiveListResponse(): MockResponse = MockResponse.Builder()
        .code(HTTP_OK)
        .body(
            """
            {
              "result": 1,
              "data": {
                "activeList": [
                  {"id": 9101, "activeType": 2, "otherId": "4", "status": 2, "userStatus": 1, "nameOne": "未签活动"},
                  {"id": 9102, "activeType": 2, "otherId": "0", "status": 2, "userStatus": 1, "nameOne": "缺勤活动"},
                  {"id": 9103, "activeType": 2, "otherId": "0", "status": 2, "userStatus": 1, "nameOne": "已签活动"}
                ]
              }
            }
            """.trimIndent(),
        )
        .build()

    private fun mockAttendInfoResponse(request: RecordedRequest): MockResponse {
        val status = when {
            request.target.contains("9101") -> 0
            request.target.contains("9102") -> 5
            else -> 1
        }
        val recId = if (status == 0) "null" else "88001"
        return MockResponse.Builder()
            .code(HTTP_OK)
            .body("""{"result":1,"msg":"success","data":{"id":$recId,"status":$status}}""")
            .build()
    }

    private fun sampleAccount(accountId: String, isPrimary: Boolean): ChaoxingAccountEntity = ChaoxingAccountEntity(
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

    private class TestLicenseEngine : LicenseEngine {
        private val mutableState = MutableStateFlow<LicenseState>(
            LicenseState.Locked(LockReason.NOT_ACTIVATED, "DEV-INIT"),
        )
        override val state: StateFlow<LicenseState> = mutableState

        fun setUnlocked(tier: LicenseTier, maxSubAccounts: Int) {
            mutableState.value = LicenseState.Unlocked(
                LicenseEntitlement("SN-VM", tier, setOf("*"), maxSubAccounts, null, false),
            )
        }

        override suspend fun getDeviceChallenge(): String = "DEV-INIT"

        override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
            Result.failure(UnsupportedOperationException())

        override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

        override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

        override suspend fun clearLicense() = Unit
    }

    private class TestGovernanceRepository : RemoteGovernanceRepository {
        private val mutableDisabled = MutableStateFlow<Map<String, String?>>(emptyMap())
        private val mutableManifest = MutableStateFlow<UpdateManifest?>(null)

        override val disabledTools: StateFlow<Map<String, String?>> = mutableDisabled
        override val latestManifest: StateFlow<UpdateManifest?> = mutableManifest

        override fun isToolDisabled(toolId: String): Boolean = toolId in mutableDisabled.value

        override fun disableReason(toolId: String): String? = mutableDisabled.value[toolId]

        override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> = error("Not used")

        override suspend fun applyManifest(manifest: UpdateManifest) {
            mutableDisabled.value = manifest.disabledTools
            mutableManifest.value = manifest
        }
    }

    private class FakeLocationService : ChaoxingLocationService {
        override suspend fun getCurrentLocation(): AppResult<ResolvedPlace> = AppResult.Success(
            ResolvedPlace(
                title = "校内定位点",
                address = "山东省青岛市黄岛区山东科技大学",
                gcj02Point = GeoPoint(36.000812, 120.122034),
                bd09Point = GeoPoint(36.007064, 120.128667),
            ),
        )

        override suspend fun searchPlaces(query: String, proximityGcj: GeoPoint?): AppResult<List<ResolvedPlace>> =
            AppResult.Success(emptyList())

        override suspend fun reverseGeocodeGcj02(gcjLatitude: Double, gcjLongitude: Double): String = "示例教学楼"
    }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_FOUND = 302
        private const val FIXED_NOW_MS = 1_700_000_000_000L
        private const val CAPACITY = 20
        private const val PERIOD_MS = 1000L
    }
}
