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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityBaseInfoDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityButtonDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityDetailDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityJoinStatusDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityPrimaryAction
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityUserStatusDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniDatabase
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccessGuard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniCreditRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniLoginOutcome
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniAccountsViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniActivityDetailViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniDetailTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabConfigViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabMode
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniMineCategory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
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
class PocketUniViewModelsTest {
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
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
            override val main: CoroutineDispatcher = testDispatcher
            override val mainImmediate: CoroutineDispatcher = testDispatcher
        }
        val gateway = PocketUniNativeGateway(
            bridge = bridge,
            hostTransport = OkHttpHostTransport(OkHttpClient(), json),
            json = json,
            dispatchers = dispatchers,
        )
        val (_, licenseCoordinator) = createTestLicenseCoordinator(LicenseTier.STANDARD, maxSubAccounts = 3)
        accessGuard = PocketUniAccessGuard(licenseCoordinator, FakeRemoteGovernanceRepository())
        val cipher = object : PocketUniSecretCipher {
            override fun encryptPassword(accountId: String, plainPassword: String): String = plainPassword
            override fun decryptPassword(accountId: String, ciphertext: String): String = ciphertext
            override fun encryptToken(accountId: String, plainToken: String): String = plainToken
            override fun decryptToken(accountId: String, ciphertext: String): String = ciphertext
        }
        accountRepository = PocketUniAccountRepository(
            gateway = gateway,
            accountDao = database.accountDao(),
            grabTaskDao = database.grabTaskDao(),
            grabEventDao = database.grabEventDao(),
            cipher = cipher,
            accessGuard = accessGuard,
            timeProvider = TimeProvider { 1_750_000_000_000L },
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
            timeProvider = TimeProvider { 1_750_000_000_000L },
            dispatchers = dispatchers,
            appScope = appScope,
        )
    }

    @After
    fun tearDown() {
        appScope.cancel()
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `home viewModel aligns protocol, deduplicates pages, and skips grab clock sync`() = runTest {
        var currentPageResp = 1
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u1","realname":"测试用户"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u1","realname":"测试用户"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":10}}"""
                "activity.filters" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[""" +
                        """{"key":"cids","name":"院系","infoList":[{"id":0,"cid":88,"name":"计算机"}]},""" +
                        """{"key":"oids","name":"组织","infoList":[{"id":0,"oid":99,"name":"团委"}]},""" +
                        """{"key":"categorys","name":"全零占位","infoList":[{"id":0,"name":"全部"}]}]}}"""
                "activity.list" -> if (payload.contains("\"page\":2")) {
                    currentPageResp = 2
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":3,"total":2,""" +
                        """"page":2,"limit":20},"list":[{"id":1,"name":"重复活动"},""" +
                        """{"id":2,"name":"第二页活动"}]}}"""
                } else {
                    currentPageResp = 1
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":3,"total":2,""" +
                        """"page":1,"limit":20},"list":[{"id":1,"name":"首页活动"}]}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }

        loginAccount("u1")
        val vm = PocketUniHomeViewModel(
            accessGuard = accessGuard,
            accountRepository = accountRepository,
            activityRepository = activityRepository,
            creditRepository = creditRepository,
            grabCoordinator = grabCoordinator,
        )

        // 默认对齐上游协议 status=0, sort=0，且 supportedFilterGroups 预过滤全零占位分组
        assertEquals(0, vm.uiState.value.statusFilter)
        assertEquals(0, vm.uiState.value.sortOption)
        assertEquals(1, vm.uiState.value.activities.size)
        assertEquals(listOf("cids", "oids"), vm.uiState.value.supportedFilterGroups.map { it.key })

        // 翻页加载去重重复 id=1
        vm.refreshActivities(resetPage = false)
        assertEquals(2, currentPageResp)
        assertEquals(listOf(1L, 2L), vm.uiState.value.activities.map { it.id })

        // 动态筛选发送 cids & oids 协议字段
        bridge.invokeLog.clear()
        vm.updateActivityFilters(status = 1, sort = 2, selectedFilters = mapOf("cids" to 88L, "oids" to 99L))
        val lastQuery = bridge.invokeLog.last { it.first == "activity.list" }.second
        assertTrue(lastQuery.contains("\"status\":1"))
        assertTrue(lastQuery.contains("\"sort\":2"))
        assertTrue(lastQuery.contains("\"cids\":[88]"))
        assertTrue(lastQuery.contains("\"oids\":[99]"))

        // 停留在 GRAB Tab 刷新时不隐式触发 clock.calibrate
        bridge.invokeLog.clear()
        vm.selectTab(PocketUniHomeTab.GRAB)
        vm.refreshCurrentTab()
        assertTrue(bridge.invokeLog.none { it.first == "clock.calibrate" })
    }

    @Test
    fun `home viewModel distinguishes refresh failure from pagination failure when list has cached items`() = runTest {
        var failNextList = false
        var failCanSign = false
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u4","realname":"重试测试"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u4","realname":"重试测试"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.list" -> if (failNextList) {
                    """{"api_version":"v1","ok":false,"error":{"code":"timeout","message":"network error"}}"""
                } else if (payload.contains("\"page\":2")) {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,""" +
                        """"page":2,"limit":20},"list":[{"id":2,"name":"二页"}]}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,""" +
                        """"page":1,"limit":20},"list":[{"id":1,"name":"首页"}]}}"""
                }
                "activity.can_sign" -> if (failCanSign) {
                    """{"api_version":"v1","ok":false,"error":{"code":"timeout","message":"can_sign failed"}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"list":[{"id":9,"name":"可签到活动"}]}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }

        loginAccount("u4")
        val vm = PocketUniHomeViewModel(
            accessGuard = accessGuard,
            accountRepository = accountRepository,
            activityRepository = activityRepository,
            creditRepository = creditRepository,
            grabCoordinator = grabCoordinator,
        )
        assertEquals(1, vm.uiState.value.activities.size)

        // 已有旧数据时刷新失败：标记为刷新错误而非翻页错误
        failNextList = true
        vm.refreshActivities(resetPage = true)
        assertNotNull(vm.uiState.value.activitiesError)
        assertFalse(vm.uiState.value.isActivitiesPaginationError)

        // 已有旧数据时加载下一页失败：标记为翻页错误
        vm.refreshActivities(resetPage = false)
        assertNotNull(vm.uiState.value.activitiesError)
        assertTrue(vm.uiState.value.isActivitiesPaginationError)

        // 无分页的 CAN_SIGN 已有旧数据时刷新失败：标记为刷新错误（isMinePaginationError=false）
        vm.selectMineCategory(PocketUniMineCategory.CAN_SIGN)
        assertEquals(1, vm.uiState.value.mineGenericItems.size)
        failCanSign = true
        vm.selectTab(PocketUniHomeTab.MINE)
        assertNotNull(vm.uiState.value.mineError)
        assertFalse(vm.uiState.value.isMinePaginationError)
    }

    @Test
    fun `activity detail viewModel validates required materials, handles tab pagination, and button state machine`() =
        runTest {
            val evalDetail = PuActivityDetailDto(
                baseInfo = PuActivityBaseInfoDto(status = 3, statusName = "已结束", joinType = 1),
                userStatus = PuActivityUserStatusDto(hasJoin = 1),
                buttonInfo = listOf(
                    PuActivityButtonDto(name = "去评价", event = "evaluate"),
                    PuActivityButtonDto(name = "取消收藏", event = "cancelCollect"),
                ),
            )
            assertEquals(PuActivityPrimaryAction.EVALUATE, evalDetail.resolvedPrimaryAction)
            assertTrue(evalDetail.isCollected)
            assertFalse(evalDetail.canScheduleGrab)

            val upcomingDetail = PuActivityDetailDto(
                baseInfo = PuActivityBaseInfoDto(status = 1, statusName = "未开始", joinType = 1),
                userStatus = PuActivityUserStatusDto(hasJoin = 0),
                buttonInfo = listOf(PuActivityButtonDto(name = "报名未开始", event = "")),
                joinStatus = PuActivityJoinStatusDto(joinStatus = 0),
            )
            assertEquals(PuActivityPrimaryAction.UNAVAILABLE, upcomingDetail.resolvedPrimaryAction)
            assertTrue(upcomingDetail.canScheduleGrab)

            val noJoinDetail = PuActivityDetailDto(
                baseInfo = PuActivityBaseInfoDto(status = 1, statusName = "未开始", joinType = 3),
                buttonInfo = listOf(PuActivityButtonDto(name = "无需报名", event = "")),
            )
            assertEquals(PuActivityPrimaryAction.UNAVAILABLE, noJoinDetail.resolvedPrimaryAction)
            assertFalse(noJoinDetail.canScheduleGrab)

            bridge.invokeHandler = { method, payload ->
                when (method) {
                    "auth.login" ->
                        """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                            """"baseUserInfo":{"username":"u2","realname":"详情测试"}}}"""
                    "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u2","realname":"详情测试"}}"""
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                    "activity.get" ->
                        """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"讲座","status":1,"joinType":1},""" +
                            """"buttonInfo":[{"name":"收藏","event":"collect"},{"name":"立即报名","event":"join"}]}}"""
                    "activity.join" -> if (payload.contains("answers")) {
                        """{"api_version":"v1","ok":true,"data":{"message":"提交成功"}}"""
                    } else {
                        """{"api_version":"v1","ok":false,"error":{"code":"materials_required",""" +
                            """"details":{"fields":[{"id":10,"title":"申请理由","type":1,"must":1},""" +
                            """{"id":11,"title":"证明附件","type":3,"must":1}]}}}"""
                    }
                    "activity.news" -> if (payload.contains("\"page\":2")) {
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,""" +
                            """"page":2,"limit":20},"list":[{"id":2,"title":"公告2"}]}}"""
                    } else {
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":2,""" +
                            """"page":1,"limit":20},"list":[{"id":1,"title":"公告1"}]}}"""
                    }
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }

            val accountId = loginAccount("u2")
            val vm = PocketUniActivityDetailViewModel(
                navKey = PocketUniNavKey.ActivityDetail(accountId = accountId, activityId = 42L, activityTitle = "讲座"),
                activityRepository = activityRepository,
            )

            vm.joinActivity()
            assertEquals(2, vm.uiState.value.pendingMaterialFields?.size)

            // 漏填必填文本与非法 URL 均在本地拦截，不触发 activity.join
            bridge.invokeLog.clear()
            vm.submitMaterialsAndJoin(mapOf(10L to "", 11L to "https://example.com/a.pdf"))
            assertNotNull(vm.uiState.value.materialValidationError)
            assertTrue(bridge.invokeLog.none { it.first == "activity.join" })

            vm.submitMaterialsAndJoin(mapOf(10L to "理由", 11L to "not-a-url"))
            assertNotNull(vm.uiState.value.materialValidationError)
            assertTrue(bridge.invokeLog.none { it.first == "activity.join" })

            // 填写合法后成功提交
            vm.submitMaterialsAndJoin(mapOf(10L to "理由", 11L to "https://example.com/a.pdf"))
            assertNull(vm.uiState.value.pendingMaterialFields)
            assertEquals(1, bridge.invokeLog.count { it.first == "activity.join" })

            // Tab 分页加载
            vm.selectTab(PocketUniDetailTab.NEWS)
            assertEquals(listOf(1L), vm.uiState.value.notices.map { it.id })
            assertTrue(vm.uiState.value.hasMoreNotices)
            vm.loadMoreTabData()
            assertEquals(listOf(1L, 2L), vm.uiState.value.notices.map { it.id })
            assertFalse(vm.uiState.value.hasMoreNotices)
        }

    @Test
    fun `grab config viewModel clears stale materials on mode or id switch and validates required fields`() = runTest {
        var capturedParams = ""
        bridge.invokeHandler = { method, _ ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u3","realname":"抢课测试"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u3","realname":"抢课测试"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.materials" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[{"id":9,"title":"个人简介","type":1,"must":1}]}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        bridge.startJobHandler = { _, paramsJson ->
            capturedParams = paramsJson
            """{"api_version":"v1","ok":true,"data":{"job_id":"job-cfg","method":"grab.run","started_at":"t"}}"""
        }

        val accountId = loginAccount("u3")
        val vm = PocketUniGrabConfigViewModel(
            navKey = PocketUniNavKey.GrabConfig(accountId = accountId, initialActivityId = 55L),
            activityRepository = activityRepository,
            grabCoordinator = grabCoordinator,
        )
        assertEquals(1, vm.uiState.value.materialFields.size)

        // 漏填必填材料时禁止启动任务
        var started = false
        vm.submit { started = true }
        assertFalse(started)
        assertNotNull(vm.uiState.value.statusMessage)

        // 切换为按关键词监控后清空残留材料，且提交时不携带 material_answers
        vm.selectMode(PocketUniGrabMode.BY_FILTER)
        assertTrue(vm.uiState.value.materialFields.isEmpty())
        assertNull(vm.uiState.value.loadedMaterialActivityId)
        vm.submit { started = true }
        assertTrue(started)
        assertTrue(capturedParams.contains("\"material_answers\":[]"))
    }

    @Test
    fun `grab config viewModel debounces rapid activity id typing before fetching materials`() =
        runTest(testDispatcher.scheduler) {
            bridge.invokeHandler = { method, _ ->
                when (method) {
                    "auth.login" ->
                        """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                            """"baseUserInfo":{"username":"u5","realname":"防抖测试"}}}"""
                    "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u5","realname":"防抖测试"}}"""
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                    "activity.materials" ->
                        """{"api_version":"v1","ok":true,"data":{"list":[{"id":1,"title":"说明","type":1,"must":0}]}}"""
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }
            val accountId = loginAccount("u5")
            val vm = PocketUniGrabConfigViewModel(
                navKey = PocketUniNavKey.GrabConfig(accountId = accountId),
                activityRepository = activityRepository,
                grabCoordinator = grabCoordinator,
            )
            vm.selectMode(PocketUniGrabMode.BY_IDS)
            bridge.invokeLog.clear()

            vm.updateActivityIdsInput("1")
            vm.updateActivityIdsInput("12")
            vm.updateActivityIdsInput("123")
            // 防抖窗口内不发出任何冗余请求
            assertEquals(0, bridge.invokeLog.count { it.first == "activity.materials" })

            testDispatcher.scheduler.advanceTimeBy(350L)
            testDispatcher.scheduler.runCurrent()
            val materialCalls = bridge.invokeLog.filter { it.first == "activity.materials" }
            assertEquals(1, materialCalls.size)
            assertTrue(materialCalls.first().second.contains("123"))
            assertEquals(123L, vm.uiState.value.loadedMaterialActivityId)
        }

    @Test
    fun `accounts viewModel hides school suggestions until query is entered and supports retry recovery`() = runTest {
        var shouldFail = true
        bridge.invokeHandler = { method, _ ->
            if (method == "school.list") {
                if (shouldFail) {
                    """{"api_version":"v1","ok":false,"error":{"code":"timeout","message":"network timeout"}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"list":[""" +
                        """{"id":1,"name":"清华大学","short":"qhdx"},""" +
                        """{"id":2,"name":"北京大学","short":"bjdx"}]}}"""
                }
            } else {
                """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }

        // 未输入关键词前绝不展示学校候选列表，也不弹出学校加载错误
        val vm = PocketUniAccountsViewModel(accountRepository, grabCoordinator)
        assertTrue(vm.uiState.value.schoolSuggestions.isEmpty())
        assertNull(vm.uiState.value.schoolsError)
        assertFalse(vm.uiState.value.hasSearchedSchools)

        // 输入关键词时若接口失败，展示错误并允许重试恢复
        vm.updateSchoolQuery("清华")
        assertNotNull(vm.uiState.value.schoolsError)
        assertTrue(vm.uiState.value.schoolSuggestions.isEmpty())

        shouldFail = false
        vm.retrySchoolSearch()
        assertNull(vm.uiState.value.schoolsError)
        assertEquals(listOf("清华大学"), vm.uiState.value.schoolSuggestions.map { it.name })
        assertTrue(vm.uiState.value.hasSearchedSchools)

        // 清空关键词后立即收起候选列表
        vm.clearSchoolQuery()
        assertEquals("", vm.uiState.value.schoolQuery)
        assertTrue(vm.uiState.value.schoolSuggestions.isEmpty())
        assertFalse(vm.uiState.value.hasSearchedSchools)
    }

    @Test
    fun `home viewModel filters credit activity records by selected module and clears filter`() = runTest {
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u6","realname":"学分测试"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u6","realname":"学分测试"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "credit.overview" ->
                    """{"api_version":"v1","ok":true,"data":{"totalCredit":5.0,""" +
                        """"activityCredit":4.0,"applyCredit":1.0}}"""
                "credit.activity_modules" ->
                    """{"api_version":"v1","ok":true,"data":{"credit":4.0,"list":[""" +
                        """{"name":"思想成长","credit":2.5,"ids":[10]},""" +
                        """{"name":"综合素质","credit":1.5,"ids":[20,21]}]}}"""
                "credit.activities" -> if (payload.contains("\"ids\":[10]")) {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,"limit":20},""" +
                        """"list":[{"id":10,"name":"思政讲座","credit":1.5,"finishStatus":"已完结"}]}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":2,"total":1,"page":1,"limit":20},""" +
                        """"list":[{"id":10,"name":"思政讲座","credit":1.5},{"id":20,"name":"志愿服务","credit":0.0}]}}"""
                }
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        loginAccount("u6")
        val vm = PocketUniHomeViewModel(
            accessGuard = accessGuard,
            accountRepository = accountRepository,
            activityRepository = activityRepository,
            creditRepository = creditRepository,
            grabCoordinator = grabCoordinator,
        )
        vm.selectTab(PocketUniHomeTab.CREDITS)
        assertEquals(2, vm.uiState.value.creditActivities.size)
        assertNull(vm.uiState.value.selectedActivityCreditModuleName)

        vm.selectCreditModuleFilter("思想成长", listOf(10L))
        assertEquals("思想成长", vm.uiState.value.selectedActivityCreditModuleName)
        assertEquals(listOf(10L), vm.uiState.value.creditActivities.map { it.id })

        // 再次点击同模块即清除筛选，恢复全部明细
        vm.selectCreditModuleFilter("思想成长", listOf(10L))
        assertNull(vm.uiState.value.selectedActivityCreditModuleName)
        assertEquals(2, vm.uiState.value.creditActivities.size)
        // 单一精确类别模块筛过的活动 10 保留「思想成长」类别缓存
        assertEquals("思想成长", vm.uiState.value.activityCategories[10L]?.displayLabel)
    }

    @Test
    fun `home viewModel resolves credit unit, enriches all-category list, and tags filtered category`() = runTest {
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u7","realname":"分类测试","creditName":"兑换学时"}}}"""
                "user.current" ->
                    """{"api_version":"v1","ok":true,"data":{"username":"u7",""" +
                        """"realname":"分类测试","creditName":"兑换学时"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.filters" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[""" +
                        """{"key":"categorys","key2":"subCategoryId","name":"活动分类","infoList":[""" +
                        """{"id":201,"name":"思想政治与道德修养","infoList":[{"id":2011,"name":"主题团日"}]},""" +
                        """{"id":202,"name":"文化艺术与身心发展","infoList":[]}]},""" +
                        """{"key":"cids","name":"院系","infoList":[{"id":0,"cid":88,"name":"计算机"}]}]}}"""
                "activity.list" -> if (payload.contains("\"categorys\":[202]")) {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,""" +
                        """"limit":20},"list":[{"id":302,"name":"音乐节","credit":1.0}]}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,""" +
                        """"limit":20},"list":[{"id":301,"name":"观影活动","credit":1.0}]}}"""
                }
                "activity.get" ->
                    """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"观影活动",""" +
                        """"categoryId":201,"categoryName":"思想政治与道德修养","subCategoryId":2011,"credit":1.0}}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }

        loginAccount("u7")
        val vm = PocketUniHomeViewModel(
            accessGuard = accessGuard,
            accountRepository = accountRepository,
            activityRepository = activityRepository,
            creditRepository = creditRepository,
            grabCoordinator = grabCoordinator,
        )

        assertEquals("兑换学时", vm.uiState.value.creditUnit)
        assertEquals(listOf("思想政治与道德修养", "文化艺术与身心发展"), vm.uiState.value.creditCategoryOrder)
        assertEquals(listOf("cids"), vm.uiState.value.moreFilterGroups.map { it.key })
        assertEquals("思想政治与道德修养 · 主题团日", vm.uiState.value.activityCategories[301L]?.displayLabel)

        // 选中单个学分类别筛选时，直接批量写入类别且不发冗余 activity.get
        bridge.invokeLog.clear()
        vm.updateActivityFilters(selectedFilters = mapOf("categorys" to 202L, "cids" to 88L))
        assertEquals(1, vm.uiState.value.activeMoreFilterCount)
        assertEquals("文化艺术与身心发展", vm.uiState.value.activityCategories[302L]?.displayLabel)
        assertTrue(bridge.invokeLog.none { it.first == "activity.get" })
    }

    @Test
    fun `grab config viewModel loads credit categories and submits selected categorys in filter mode`() = runTest {
        var capturedParams = ""
        bridge.invokeHandler = { method, _ ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"t","sid":1001,"deadline":1900000000,""" +
                        """"baseUserInfo":{"username":"u8","realname":"分类抢课"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u8","realname":"分类抢课"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.filters" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[""" +
                        """{"key":"categorys","name":"活动分类","infoList":[""" +
                        """{"id":501,"name":"思想政治与道德修养"},{"id":502,"name":"社会实践与志愿服务"}]}]}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        bridge.startJobHandler = { _, paramsJson ->
            capturedParams = paramsJson
            """{"api_version":"v1","ok":true,"data":{"job_id":"job-cat","method":"grab.run","started_at":"t"}}"""
        }

        val accountId = loginAccount("u8")
        val vm = PocketUniGrabConfigViewModel(
            navKey = PocketUniNavKey.GrabConfig(accountId = accountId),
            activityRepository = activityRepository,
            grabCoordinator = grabCoordinator,
        )
        assertEquals(2, vm.uiState.value.categoryOptions.size)
        vm.toggleCategory(501L)
        vm.toggleCategory(502L)
        vm.toggleCategory(501L)
        assertEquals(setOf(502L), vm.uiState.value.selectedCategoryIds)

        var started = false
        vm.submit { started = true }
        assertTrue(started)
        assertTrue(capturedParams.contains("\"categorys\":[502]"))
    }

    private suspend fun loginAccount(username: String): String {
        val res = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), username, "pwd")
        return (res as PocketUniLoginOutcome.Success).account.id
    }
}
