package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.feature.pocketuni.api.PocketUniNavKey
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterOptionDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniDatabase
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccessGuard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityCategoryInfo
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniCreditRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniLoginOutcome
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.firstNonBlankString
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniCreditSubTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabConfigViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabMode
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PocketUniReviewRegressionsTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: PocketUniDatabase
    private lateinit var bridge: FakePocketUniNativeBridge
    private lateinit var appScope: CoroutineScope
    private lateinit var accessGuard: PocketUniAccessGuard
    private lateinit var accountRepository: PocketUniAccountRepository
    private lateinit var activityRepository: PocketUniActivityRepository
    private lateinit var creditRepository: PocketUniCreditRepository
    private lateinit var grabCoordinator: PocketUniGrabCoordinator
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PocketUniDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        bridge = FakePocketUniNativeBridge()
        appScope = CoroutineScope(SupervisorJob() + testDispatcher)
        initRepositories(testDispatcher)
    }

    @After
    fun tearDown() {
        appScope.cancel()
        database.close()
        Dispatchers.resetMain()
    }

    private fun initRepositories(ioDispatcher: CoroutineDispatcher) {
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = ioDispatcher
            override val default: CoroutineDispatcher = ioDispatcher
            override val main: CoroutineDispatcher = testDispatcher
            override val mainImmediate: CoroutineDispatcher = testDispatcher
        }
        val gateway = PocketUniNativeGateway(bridge, OkHttpHostTransport(OkHttpClient(), json), json, dispatchers)
        val (_, licenseCoordinator) = createTestLicenseCoordinator(LicenseTier.PRO, maxSubAccounts = 3)
        accessGuard = PocketUniAccessGuard(licenseCoordinator, FakeRemoteGovernanceRepository())
        val cipher = object : PocketUniSecretCipher {
            override fun encryptPassword(accountId: String, plainPassword: String): String = "e:$plainPassword"
            override fun decryptPassword(accountId: String, ciphertext: String): String = ciphertext.removePrefix("e:")
            override fun encryptToken(accountId: String, plainToken: String): String = "t:$plainToken"
            override fun decryptToken(accountId: String, ciphertext: String): String = ciphertext.removePrefix("t:")
        }
        accountRepository = PocketUniAccountRepository(
            gateway = gateway,
            accountDao = database.accountDao(),
            grabTaskDao = database.grabTaskDao(),
            grabEventDao = database.grabEventDao(),
            cipher = cipher,
            accessGuard = accessGuard,
            timeProvider = TimeProvider { PU_REG_NOW_MS },
        )
        activityRepository = PocketUniActivityRepository(gateway, accountRepository)
        creditRepository = PocketUniCreditRepository(gateway, accountRepository)
        grabCoordinator = PocketUniGrabCoordinator(
            gateway = gateway,
            accountRepository = accountRepository,
            grabTaskDao = database.grabTaskDao(),
            grabEventDao = database.grabEventDao(),
            accessGuard = accessGuard,
            serviceController = object : PocketUniGrabForegroundServiceController {
                override fun ensureRunning() = Unit
                override fun stopIfIdle() = Unit
            },
            timeProvider = TimeProvider { PU_REG_NOW_MS },
            dispatchers = dispatchers,
            appScope = appScope,
        )
    }

    @Test
    fun `normalizeDevice converges all values to pc and firstNonBlankString skips empty json strings`() {
        assertEquals("pc", PocketUniNativeGateway.normalizeDevice(null))
        assertEquals("pc", PocketUniNativeGateway.normalizeDevice(""))
        assertEquals("pc", PocketUniNativeGateway.normalizeDevice("android"))
        assertEquals("pc", PocketUniNativeGateway.normalizeDevice("PC"))
        assertEquals("pc", PocketUniNativeGateway.normalizeDevice("web"))

        val jsonObj = buildJsonObject {
            put("categoryName", "")
            put("moduleName", "  ")
            put("typeName", "社会实践")
            put("name", "")
            put("title", "暑期实践")
        }
        assertEquals("社会实践", jsonObj.firstNonBlankString("categoryName", "moduleName", "typeName"))
        assertEquals("暑期实践", jsonObj.firstNonBlankString("name", "title"))
        assertNull(buildJsonObject { put("categoryName", "") }.firstNonBlankString("categoryName", "moduleName"))
    }

    @Test
    fun `categoryCache clears stale subCategory on primary change, skips probed empty, and backfills subName`() =
        runTest {
            val detailCalls = AtomicInteger(0)
            bridge.invokeHandler = { method, payload ->
                when (method) {
                    "auth.login" -> LOGIN_OK_JSON
                    "user.current" -> USER_OK_JSON
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                    "activity.get" -> {
                        detailCalls.incrementAndGet()
                        if (payload.contains("801")) {
                            """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"有二级",""" +
                                """"categoryId":1,"categoryName":"社会实践","subCategoryId":101}}}"""
                        } else {
                            """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"无分类活动"}}}"""
                        }
                    }

                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }
            val accountId = login("u_cache")

            // 1. 跨主分类合并时必须清空旧二级分类
            val merged = PocketUniActivityCategoryInfo(1L, "社会实践", 101L, "暑期三下乡")
                .mergeWith(PocketUniActivityCategoryInfo(2L, "志愿服务"))
            assertEquals("志愿服务", merged.displayLabel)
            assertEquals(0L, merged.subCategoryId)
            assertEquals("", merged.subCategoryName)

            // 2. 详情先于 filters 返回时，后续 filters 到来自动回填 subCategoryName
            activityRepository.enrichActivityCategories(accountId, listOf(801L, 802L))
            assertEquals("社会实践", activityRepository.categoryCache.snapshotForAccount(accountId)[801L]?.displayLabel)
            activityRepository.categoryCache.recordFilterGroups(
                accountId,
                listOf(
                    PuActivityFilterGroupDto(
                        key = "categorys",
                        infoList = listOf(
                            PuActivityFilterOptionDto(
                                id = 1L,
                                name = "社会实践",
                                infoList = listOf(PuActivityFilterOptionDto(id = 101L, name = "暑期三下乡")),
                            ),
                        ),
                    ),
                ),
            )
            assertEquals(
                "社会实践 · 暑期三下乡",
                activityRepository.categoryCache.snapshotForAccount(accountId)[801L]?.displayLabel,
            )

            // 3. 无分类活动 802 已标记 probedEmpty，再次补全不再发重复 activity.get
            val callsBefore = detailCalls.get()
            activityRepository.enrichActivityCategories(accountId, listOf(801L, 802L))
            assertEquals(callsBefore, detailCalls.get())
        }

    @Test
    fun `homeViewModel isolates credit refresh and sub-tab filter concurrency and avoids aggregated cache pollution`() =
        runTest {
            initRepositories(Dispatchers.IO)
            val allCreditStarted = CountDownLatch(1)
            val releaseAllCredit = CountDownLatch(1)
            val applyStarted = CountDownLatch(1)
            val releaseApply = CountDownLatch(1)

            bridge.invokeHandler = { method, payload ->
                when (method) {
                    "auth.login" -> LOGIN_OK_JSON
                    "user.current" -> USER_OK_JSON
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                    "credit.overview" ->
                        """{"api_version":"v1","ok":true,"data":{"totalCredit":5.0,""" +
                            """"activityCredit":4.0,"applyCredit":1.0}}"""
                    "credit.activity_modules" ->
                        """{"api_version":"v1","ok":true,"data":{"credit":4.0,"list":[""" +
                            """{"name":"综合素质","credit":3.0,"ids":[10,11]}]}}"""
                    "credit.activities" -> if (payload.contains("\"ids\":[10,11]")) {
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,""" +
                            """"limit":20},"list":[{"id":50,"name":"聚合模块活动","credit":1.0}]}}"""
                    } else {
                        allCreditStarted.countDown()
                        releaseAllCredit.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":1,"page":1,""" +
                            """"limit":20},"list":[{"id":50,"name":"聚合模块活动","credit":1.0},""" +
                            """{"id":51,"name":"全量活动","credit":1.0}]}}"""
                    }
                    "credit.applies" -> if (payload.contains("\"ids\":[99]")) {
                        applyStarted.countDown()
                        releaseApply.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,""" +
                            """"limit":20},"list":[{"name":"成果申报A","credit":"1.0"}]}}"""
                    } else {
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":0,"total":1,"page":1,""" +
                            """"limit":20},"list":[]}}"""
                    }
                    "activity.get" ->
                        """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"聚合模块活动",""" +
                            """"categoryId":10,"categoryName":"社会实践","subCategoryId":0}}}"""
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }
            val accountId = login("u_credit_race")
            activityRepository.categoryCache.record(
                accountId,
                50L,
                PocketUniActivityCategoryInfo(10L, "社会实践", 101L, "暑期三下乡"),
            )
            val vm = PocketUniHomeViewModel(
                accessGuard,
                accountRepository,
                activityRepository,
                creditRepository,
                grabCoordinator,
            )
            vm.selectTab(PocketUniHomeTab.CREDITS)
            assertTrue(allCreditStarted.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))

            // 趁全量刷新未返回，先筛活动学分聚合模块，再切到成果学分筛另一模块
            vm.selectCreditModuleFilter("综合素质", listOf(10L, 11L))
            awaitPuState(vm.uiState) { it.creditActivities.map { a -> a.id } == listOf(50L) }
            vm.selectCreditSubTab(PocketUniCreditSubTab.APPLY)
            vm.selectCreditModuleFilter("成果模块", listOf(99L))
            assertTrue(applyStarted.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))

            // 释放滞后的全量刷新与成果筛选，验证各自互不覆写、互不取消，且聚合名不污染全局精确分类
            releaseAllCredit.countDown()
            releaseApply.countDown()
            awaitPuState(vm.uiState) { !it.isLoadingCredits && it.creditApplies.size == 1 }
            assertEquals(listOf(50L), vm.uiState.value.creditActivities.map { it.id })
            assertEquals("社会实践 · 暑期三下乡", vm.uiState.value.activityCategories[50L]?.displayLabel)
        }

    @Test
    fun `homeViewModel pagination does not cancel in-flight page1 category enrichment`() = runTest {
        initRepositories(Dispatchers.IO)
        val page1EnrichStarted = CountDownLatch(1)
        val releasePage1Enrich = CountDownLatch(1)
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" -> LOGIN_OK_JSON
                "user.current" -> USER_OK_JSON
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.list" -> if (payload.contains("\"page\":2")) {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,"page":2,"limit":1},""" +
                        """"list":[{"id":602,"name":"第二页活动","credit":1.0}]}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,"page":1,"limit":1},""" +
                        """"list":[{"id":601,"name":"第一页活动","credit":1.0}]}}"""
                }
                "activity.get" -> if (payload.contains("601")) {
                    page1EnrichStarted.countDown()
                    releasePage1Enrich.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
                    """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"第一页活动",""" +
                        """"categoryId":1,"categoryName":"思想成长"}}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"第二页活动",""" +
                        """"categoryId":2,"categoryName":"志愿服务"}}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        login("u_page_enrich")
        val vm = PocketUniHomeViewModel(
            accessGuard,
            accountRepository,
            activityRepository,
            creditRepository,
            grabCoordinator,
        )
        assertTrue(page1EnrichStarted.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))

        // 第 1 页补全尚未结束即翻至第 2 页
        vm.refreshActivities(resetPage = false)
        awaitPuState(vm.uiState) { it.activities.map { a -> a.id } == listOf(601L, 602L) }
        releasePage1Enrich.countDown()

        val enriched = awaitPuState(vm.uiState) {
            it.activityCategories[601L]?.displayLabel == "思想成长" &&
                it.activityCategories[602L]?.displayLabel == "志愿服务"
        }
        assertEquals("思想成长", enriched.activityCategories[601L]?.displayLabel)
        assertEquals("志愿服务", enriched.activityCategories[602L]?.displayLabel)
    }

    @Test
    fun `grabConfigViewModel blocks double submit and validates materials even during debounce window`() = runTest {
        val startCount = AtomicInteger(0)
        bridge.invokeHandler = { method, _ ->
            when (method) {
                "auth.login" -> LOGIN_OK_JSON
                "user.current" -> USER_OK_JSON
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.materials" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[{"id":1,"title":"手机号",""" +
                        """"type":1,"must":1}]}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        bridge.startJobHandler = { _, _ ->
            startCount.incrementAndGet()
            """{"api_version":"v1","ok":true,"data":{"job_id":"j1","method":"grab.run","started_at":"t"}}"""
        }
        val accountId = login("u_grab_mat")
        val vm = PocketUniGrabConfigViewModel(
            navKey = PocketUniNavKey.GrabConfig(accountId = accountId),
            activityRepository = activityRepository,
            grabCoordinator = grabCoordinator,
        )
        vm.selectMode(PocketUniGrabMode.BY_IDS)
        vm.updateActivityIdsInput("7001")
        // 仍在 300ms 防抖窗口内立即提交，应自动拉取材料并拦截缺失的必填项
        var started = false
        vm.submit { started = true }
        assertFalse(started)
        assertEquals(0, startCount.get())
        assertEquals(1, vm.uiState.value.materialFields.size)
        assertNotNull(vm.uiState.value.statusMessage)

        // 填写必填项后在 StandardTestDispatcher 下连点两次提交，仅触发一次任务启动
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        vm.updateMaterialInput(1L, "13800138000")
        vm.submit { started = true }
        vm.submit { started = true }
        advanceUntilIdle()
        assertTrue(started)
        assertEquals(1, startCount.get())
    }

    @Test
    fun `homeViewModel canceling multiple active enrich jobs never throws ConcurrentModificationException`() = runTest {
        initRepositories(Dispatchers.IO)
        val round1Started = CountDownLatch(2)
        val releaseRound1 = CountDownLatch(1)
        val round2Started = CountDownLatch(2)
        val releaseRound2 = CountDownLatch(1)
        val phase = AtomicInteger(1)
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" -> LOGIN_OK_JSON
                "user.current" -> USER_OK_JSON
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.list" -> cmeActivityListJson(
                    baseId = if (phase.get() == 1) 800 else 810,
                    isPage2 = payload.contains("\"page\":2"),
                )
                "activity.get" -> {
                    awaitCmeEnrichGate(payload, round1Started, releaseRound1, round2Started, releaseRound2)
                    """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"活动",""" +
                        """"categoryId":1,"categoryName":"思想成长"}}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        val firstAccountId = login("u_cme_1")
        val secondAccountId = login("u_cme_2")
        val vm = PocketUniHomeViewModel(
            accessGuard,
            accountRepository,
            activityRepository,
            creditRepository,
            grabCoordinator,
        )
        // 阶段 1：当前激活账号为 secondAccountId，翻至第 2 页使 activityEnrichJobs 持有 2 个在途补全，触发重置刷新取消
        awaitPuState(vm.uiState) {
            it.selectedAccount?.id == secondAccountId && it.activities.map { a -> a.id } == listOf(801L)
        }
        vm.refreshActivities(resetPage = false)
        assertTrue(round1Started.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))
        vm.refreshActivities(resetPage = true)
        releaseRound1.countDown()

        // 阶段 2：切到 firstAccountId 后同样翻至第 2 页持有 2 个在途补全，再切回 secondAccountId 验证切号取消无异常
        phase.set(2)
        vm.selectAccount(firstAccountId)
        awaitPuState(vm.uiState) {
            it.selectedAccount?.id == firstAccountId && it.activities.map { a -> a.id } == listOf(811L)
        }
        vm.refreshActivities(resetPage = false)
        assertTrue(round2Started.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))
        vm.selectAccount(secondAccountId)
        releaseRound2.countDown()
        val switchedBack = awaitPuState(vm.uiState) {
            it.selectedAccount?.id == secondAccountId && !it.isLoadingActivities
        }
        assertEquals(secondAccountId, switchedBack.selectedAccount?.id)
    }

    private fun cmeActivityListJson(baseId: Int, isPage2: Boolean): String {
        val page = if (isPage2) 2 else 1
        val itemId = baseId + page
        val name = if (isPage2) "二页活动" else "一页活动"
        return """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,"page":$page,"limit":1},""" +
            """"list":[{"id":$itemId,"name":"$name","credit":1.0}]}}"""
    }

    private fun awaitCmeEnrichGate(
        payload: String,
        round1Started: CountDownLatch,
        releaseRound1: CountDownLatch,
        round2Started: CountDownLatch,
        releaseRound2: CountDownLatch,
    ) {
        when {
            payload.contains("801") || payload.contains("802") -> {
                round1Started.countDown()
                releaseRound1.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
            }
            payload.contains("811") || payload.contains("812") -> {
                round2Started.countDown()
                releaseRound2.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    @Test
    fun `categoryCache resolves subCategoryId-only activity and top-level subCategoryId filter group`() = runTest {
        val detailCalls = AtomicInteger(0)
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" -> LOGIN_OK_JSON
                "user.current" -> USER_OK_JSON
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.get" -> {
                    detailCalls.incrementAndGet()
                    if (payload.contains("9101")) {
                        """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"仅子类活动",""" +
                            """"categoryId":0,"categoryName":"","subCategoryId":88}}}"""
                    } else {
                        """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"后查仅子类",""" +
                            """"categoryId":0,"categoryName":"","subCategoryId":89}}}"""
                    }
                }
                "activity.filters" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[{"key":"subCategoryId","name":"细分方向",""" +
                        """"infoList":[{"id":88,"name":"科创竞赛"},{"id":89,"name":"社会调研"}]}]}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        val accountId = login("u_subonly")

        // 先拉取仅有 subCategoryId 的详情：尚未获取筛选字典前暂标为 probedEmpty，避免反复重拉
        activityRepository.enrichActivityCategories(accountId, listOf(9101L))
        activityRepository.enrichActivityCategories(accountId, listOf(9101L))
        assertEquals(1, detailCalls.get())
        assertTrue(activityRepository.categoryCache.isProbedEmpty(accountId, 9101L))

        // 拉取仅有独立顶级 subCategoryId 分组的 filters 后：自动提取映射、回填 9101 并清除 probedEmpty
        activityRepository.getActivityFilters(accountId)
        assertEquals("科创竞赛", activityRepository.categoryCache.snapshotForAccount(accountId)[9101L]?.displayLabel)
        assertFalse(activityRepository.categoryCache.isProbedEmpty(accountId, 9101L))

        // 已有字典后再拉取 9102（仅 subCategoryId=89）：直接命中可见标签，不标空且再次补全时不重复请求
        activityRepository.enrichActivityCategories(accountId, listOf(9102L))
        activityRepository.enrichActivityCategories(accountId, listOf(9102L))
        assertEquals(2, detailCalls.get())
        assertEquals("社会调研", activityRepository.categoryCache.snapshotForAccount(accountId)[9102L]?.displayLabel)
        assertFalse(activityRepository.categoryCache.isProbedEmpty(accountId, 9102L))
    }

    @Test
    fun `grabConfigViewModel blocks submit when materials fetch fails or activity id changes in flight`() = runTest {
        initRepositories(Dispatchers.IO)
        val startCount = AtomicInteger(0)
        val fetchStarted = CountDownLatch(1)
        val releaseFetch = CountDownLatch(1)
        var failMaterials = true
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" -> LOGIN_OK_JSON
                "user.current" -> USER_OK_JSON
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.materials" -> if (failMaterials) {
                    """{"api_version":"v1","ok":false,"error":{"code":"network","message":"材料接口超时"}}"""
                } else {
                    if (payload.contains("7101")) {
                        fetchStarted.countDown()
                        releaseFetch.await(PU_WAIT_MS, TimeUnit.MILLISECONDS)
                    }
                    """{"api_version":"v1","ok":true,"data":{"list":[{"id":2,"title":"学号","type":1,"must":1}]}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        bridge.startJobHandler = { _, _ ->
            startCount.incrementAndGet()
            """{"api_version":"v1","ok":true,"data":{"job_id":"j2","method":"grab.run","started_at":"t"}}"""
        }
        val accountId = login("u_grab_fail")
        val vm = PocketUniGrabConfigViewModel(
            navKey = PocketUniNavKey.GrabConfig(accountId = accountId),
            activityRepository = activityRepository,
            grabCoordinator = grabCoordinator,
        )
        vm.selectMode(PocketUniGrabMode.BY_IDS)
        vm.updateActivityIdsInput("7101")

        // 场景 1：材料接口失败时必须阻断提交并给出错误提示
        var started = false
        vm.submit { started = true }
        awaitPuState(vm.uiState) { !it.isSubmitting && it.statusMessage != null }
        assertFalse(started)
        assertEquals(0, startCount.get())

        // 场景 2：立即拉取材料挂起期间目标 ID 变更为 7102，释放后不得绕过 7102 校验直接启动
        failMaterials = false
        vm.submit { started = true }
        assertTrue(fetchStarted.await(PU_WAIT_MS, TimeUnit.MILLISECONDS))
        vm.updateActivityIdsInput("7102")
        releaseFetch.countDown()
        awaitPuState(vm.uiState) { !it.isSubmitting }
        assertFalse(started)
        assertEquals(0, startCount.get())
    }

    private suspend fun login(username: String): String {
        val res = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), username, "pwd")
        return (res as PocketUniLoginOutcome.Success).account.id
    }

    private suspend fun <T> awaitPuState(flow: kotlinx.coroutines.flow.StateFlow<T>, predicate: (T) -> Boolean): T =
        withContext(Dispatchers.Default) {
            withTimeout(PU_WAIT_MS) { flow.first(predicate) }
        }

    private companion object {
        const val PU_REG_NOW_MS = 1_750_000_000_000L
        const val PU_WAIT_MS = 5_000L
        const val LOGIN_OK_JSON =
            """{"api_version":"v1","ok":true,"data":{"token":"tok","sid":1001,"deadline":1900000000,""" +
                """"baseUserInfo":{"username":"u","realname":"测试用户","creditName":"学分"}}}"""
        const val USER_OK_JSON =
            """{"api_version":"v1","ok":true,"data":{"username":"u","realname":"测试用户","creditName":"学分"}}"""
    }
}
