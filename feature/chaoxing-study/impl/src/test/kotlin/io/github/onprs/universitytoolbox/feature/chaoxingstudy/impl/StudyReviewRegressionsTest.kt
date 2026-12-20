package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseEngine
import io.github.onprs.universitytoolbox.core.license.api.LicenseEntitlement
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.core.update.UpdateManifest
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSessionCookie
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCookie
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxSession
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudySnapshotDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyWorkDraftEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetManager
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyAccessGuard
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundServiceController
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyMediaTaskRunner
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanStorage
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudySessionAssembler
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyWorkCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuSolveAuditor
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubViewModel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
class StudyReviewRegressionsTest {

    private lateinit var context: Context
    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var prefs: StudyPreferencesRepository
    private lateinit var sessionProvider: RegFakeSessionProvider
    private lateinit var licenseCoordinator: LicenseCoordinator
    private lateinit var viewModelStore: ViewModelStore
    private val coordinatorJobs = CopyOnWriteArrayList<CompletableJob>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModelStore = ViewModelStore()
        coordinatorJobs.clear()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ChaoxingStudyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bridge = FakeByebyeocsNativeBridge()
        prefs = StudyPreferencesRepository(db.preferenceDao())
        sessionProvider = RegFakeSessionProvider()
        licenseCoordinator = LicenseCoordinator(RegProLicenseEngine(), TimeProvider { REG_NOW_MS })
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        runBlocking { coordinatorJobs.forEach { it.cancelAndJoin() } }
        coordinatorJobs.clear()
        db.close()
        Dispatchers.resetMain()
    }

    private fun buildCoordinator(
        dispatchers: DispatcherProvider = RegUnconfinedDispatchers,
        snapshotDao: StudySnapshotDao = db.snapshotDao(),
    ): StudyPlanCoordinator {
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, RegNoopCache, json, dispatchers)
        val timeProvider = TimeProvider { REG_NOW_MS }
        val assembler = StudySessionAssembler(sessionProvider)
        val fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, dispatchers)
        val storage = StudyPlanStorage(db.planDao(), snapshotDao, db.taskDao(), db.runLogDao(), prefs, timeProvider)
        val accessGuard = StudyAccessGuard(licenseCoordinator, RegGovernanceRepo)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        val tikuRepo = TikuRepository(
            db.tikuModelDao(),
            db.tikuCacheDao(),
            TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            RegPlainCipher,
            gateway,
            transport,
            accessGuard,
            json,
            timeProvider,
        )
        val workCoord = StudyWorkCoordinator(
            gateway,
            assembler,
            fontManager,
            tikuRepo,
            accessGuard,
            db.taskDao(),
            db.workDraftDao(),
            json,
            timeProvider,
        )
        val job = SupervisorJob().also { coordinatorJobs.add(it) }
        return StudyPlanCoordinator(
            mediaRunner,
            workCoord,
            storage,
            accessGuard,
            RegNoopServiceController,
            CoroutineScope(job + dispatchers.io),
        )
    }

    private inline fun <reified T : ViewModel> trackVm(key: String, crossinline create: () -> T): T {
        val factory = object : ViewModelProvider.Factory {
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                @Suppress("UNCHECKED_CAST")
                return create() as VM
            }
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    @Test
    fun `standardTestDispatcher rapid A-B-A switch never stalls account A course sync`() = runTest {
        val stdMain = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(stdMain)
        val coordinator = buildCoordinator(dispatchers = RegUnconfinedDispatchers)
        bridge.cxHandler = { method, _ ->
            if (method == "course.list") {
                """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                    """{"course_id":"c_fast","class_id":"cl1","cpi":"cp1","title":"高速切号测试课"}]}}"""
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(
            listOf(regAccount("acc-1", "10001", "甲"), regAccount("acc-2", "20002", "乙")),
        )

        val vm = trackVm("std_aba") {
            StudyHubViewModel(sessionProvider, coordinator, licenseCoordinator, RegGovernanceRepo)
        }
        val collectJob = backgroundScope.launch(stdMain) { vm.uiState.collect {} }

        // 同一帧内快速 A -> B -> A（StandardTestDispatcher 尚未执行中间协程）
        vm.selectAccount("acc-2")
        vm.selectAccount("acc-1")
        advanceUntilIdle()

        val settled = awaitRegState(vm.uiState) {
            !it.isSyncingCourses && it.courses.any { c -> c.courseId == "c_fast" }
        }
        assertEquals("acc-1", settled.selectedAccountId)
        assertEquals(listOf("c_fast"), settled.courses.map { it.courseId })
        collectJob.cancel()
    }

    @Test
    fun `interrupted full progress refresh resumes remaining cached courses when switching back`() = runTest {
        val coordinator = buildCoordinator(dispatchers = RegIoDispatchers)
        seedSnapshot("acc-1", "c1", total = 2, passed = 0, modifiedAt = 10L)
        seedSnapshot("acc-1", "c2", total = 2, passed = 0, modifiedAt = 10L)
        val c2Started = CountDownLatch(1)
        val releaseC2 = CountDownLatch(1)
        val c1Round = AtomicInteger(0)
        val c2Round = AtomicInteger(0)

        bridge.cxHandler = { method, paramsJson ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.list" -> if (paramsJson.contains("20002")) {
                    """{"schema_version":"v1","ok":true,"data":{"courses":[]}}"""
                } else {
                    """{"schema_version":"v1","ok":true,"data":{"courses":[
                        {"course_id":"c1","class_id":"cl1","cpi":"cp1","title":"课程1"},
                        {"course_id":"c2","class_id":"cl1","cpi":"cp1","title":"课程2"}
                    ]}}"""
                }

                "course.discover" -> {
                    val isC2 = paramsJson.contains("\"course_id\":\"c2\"")
                    if (isC2 && c2Round.incrementAndGet() == 1) {
                        c2Started.countDown()
                        releaseC2.await(REG_WAIT_MS, TimeUnit.MILLISECONDS)
                    } else if (!isC2) {
                        c1Round.incrementAndGet()
                    }
                    val cid = if (isC2) "c2" else "c1"
                    """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"$cid","class_id":"cl1",""" +
                        """"cpi":"cp1"},"title":"课程","platform_modified_at":20,"chapters":[""" +
                        """{"chapter_id":"ch1","number":"1","title":"节","sort_order":1,"attachments":[""" +
                        """{"card_index":0,"object_id":"o1","task_point_id":"j1","kind":"video","passed":true},""" +
                        """{"card_index":0,"object_id":"o2","task_point_id":"j2","kind":"video","passed":true}]}]}}"""
                }

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(
            listOf(regAccount("acc-1", "10001", "甲"), regAccount("acc-2", "20002", "乙")),
        )

        val vm = trackVm("hub_resume_full") {
            StudyHubViewModel(sessionProvider, coordinator, licenseCoordinator, RegGovernanceRepo)
        }
        val collectJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
        assertTrue(c2Started.await(REG_WAIT_MS, TimeUnit.MILLISECONDS))

        // 切到 acc-2 中断 acc-1 的进度刷新，再释放阻塞并切回 acc-1
        vm.selectAccount("acc-2")
        releaseC2.countDown()
        awaitRegState(vm.uiState) { it.selectedAccountId == "acc-2" && !it.isSyncingCourses }

        vm.selectAccount("acc-1")
        val resumed = awaitRegState(vm.uiState) { state ->
            state.selectedAccountId == "acc-1" &&
                state.syncingProgressCourseKeys.isEmpty() &&
                state.courses.size == 2 &&
                state.courses.all { it.passedTaskPoints == 2 }
        }
        assertEquals(listOf(2, 2), resumed.courses.map { it.passedTaskPoints })
        collectJob.cancel()
    }

    @Test
    fun `discoverCourse deduplicates singleflight, preserves concurrent task completion, and skips ghost course`() =
        runTest {
            val coordinator = buildCoordinator(dispatchers = RegIoDispatchers)
            seedSnapshot("acc-1", "c_sf", total = 1, passed = 0, modifiedAt = 10L)
            val discoverStarted = CountDownLatch(1)
            val releaseDiscover = CountDownLatch(1)
            val discoverCalls = AtomicInteger(0)

            bridge.cxHandler = { method, _ ->
                when (method) {
                    "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                    "course.discover" -> {
                        discoverCalls.incrementAndGet()
                        discoverStarted.countDown()
                        releaseDiscover.await(REG_WAIT_MS, TimeUnit.MILLISECONDS)
                        """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_sf","class_id":"cl1",""" +
                            """"cpi":"cp1"},"title":"并发测试课","platform_modified_at":10,"chapters":[""" +
                            """{"chapter_id":"ch1","number":"1.1","title":"章1","sort_order":1,"attachments":[""" +
                            """{"card_index":0,"object_id":"o1","task_point_id":"dup_job","kind":"document",""" +
                            """"passed":false}]}]}}"""
                    }

                    else -> """{"schema_version":"v1","ok":true,"data":{}}"""
                }
            }
            val ref = CxCourseRef("c_sf", "cl1", "cp1")
            val first = async(Dispatchers.IO) { coordinator.discoverCourse("acc-1", ref) }
            val second = async(Dispatchers.IO) { coordinator.discoverCourse("acc-1", ref) }
            assertTrue(discoverStarted.await(REG_WAIT_MS, TimeUnit.MILLISECONDS))

            // 在 discoverCourse 在途期间写入已完成快照（模拟后台计划完成回写）
            val current = db.snapshotDao().getCourse("acc-1", "c_sf", "cl1")!!
            db.snapshotDao().upsert(
                current.copy(
                    chaptersJson = """[{"chapter_id":"ch1","number":"1.1","title":"章1","sort_order":1,""" +
                        """"attachments":[{"card_index":0,"object_id":"o1","task_point_id":"dup_job",""" +
                        """"kind":"document","passed":true,"passed_known":true}]}]""",
                    totalTaskPoints = 1,
                    passedTaskPoints = 1,
                    syncedAtMs = current.syncedAtMs + 1L,
                ),
            )
            releaseDiscover.countDown()
            val results = awaitAll(first, second)
            assertTrue(results.all { it is AppResult.Success })
            assertEquals(1, discoverCalls.get())
            assertEquals(1, db.snapshotDao().getCourse("acc-1", "c_sf", "cl1")?.passedTaskPoints)

            // 已退选删除的课程在 allowCreateIfMissing = false 下不得复活
            db.snapshotDao().deleteByAccount("acc-1")
            val ghostRes = coordinator.discoverCourse("acc-1", ref, allowCreateIfMissing = false)
            assertTrue(ghostRes is AppResult.Success)
            assertNull(db.snapshotDao().getCourse("acc-1", "c_sf", "cl1"))

            // 后台 allowCreateIfMissing = false 并发进行时，前台 allowCreateIfMissing = true 加入必须确保本地落盘
            val bgStarted = CountDownLatch(1)
            val releaseBg = CountDownLatch(1)
            bridge.cxHandler = { method, _ ->
                when (method) {
                    "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                    "course.discover" -> {
                        bgStarted.countDown()
                        releaseBg.await(REG_WAIT_MS, TimeUnit.MILLISECONDS)
                        """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_sf","class_id":"cl1",""" +
                            """"cpi":"cp1"},"title":"前台落盘测试课","platform_modified_at":20,"chapters":[""" +
                            """{"chapter_id":"ch1","number":"1","title":"章1","sort_order":1,"attachments":[]}]}}"""
                    }
                    else -> """{"schema_version":"v1","ok":true,"data":{}}"""
                }
            }
            val bg = async(Dispatchers.IO) { coordinator.discoverCourse("acc-1", ref, allowCreateIfMissing = false) }
            assertTrue(bgStarted.await(REG_WAIT_MS, TimeUnit.MILLISECONDS))
            val fg = async(Dispatchers.IO) { coordinator.discoverCourse("acc-1", ref, allowCreateIfMissing = true) }
            releaseBg.countDown()
            assertTrue(awaitAll(bg, fg).all { it is AppResult.Success })
            assertNotNull(db.snapshotDao().getCourse("acc-1", "c_sf", "cl1"))
        }

    @Test
    fun `completed task write-back matches exact chapter-job-object and skips closed or other chapters`() = runTest {
        val coordinator = buildCoordinator(dispatchers = RegUnconfinedDispatchers)
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.discover" ->
                    """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_dup","class_id":"cl1",""" +
                        """"cpi":"cp1"},"title":"同名任务点测试","platform_modified_at":50,"chapters":[""" +
                        """{"chapter_id":"ch1","number":"1","title":"章1","sort_order":1,"closed":false,""" +
                        """"attachments":[{"card_index":0,"object_id":"objA","task_point_id":"same_job",""" +
                        """"kind":"document","passed":false}]},""" +
                        """{"chapter_id":"ch2","number":"2","title":"章2","sort_order":2,"closed":false,""" +
                        """"attachments":[{"card_index":0,"object_id":"objB","task_point_id":"same_job",""" +
                        """"kind":"document","passed":false}]},""" +
                        """{"chapter_id":"ch3","number":"3","title":"章3","sort_order":3,"closed":true,""" +
                        """"attachments":[{"card_index":0,"object_id":"objA","task_point_id":"same_job",""" +
                        """"kind":"document","passed":false}]}]}}"""

                "document.execute" ->
                    """{"schema_version":"v1","ok":true,"data":{"platform_completion":{"status":"confirmed",""" +
                        """"passed":true}}}"""

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val ref = CxCourseRef("c_dup", "cl1", "cp1")
        assertTrue(coordinator.discoverCourse("acc-1", ref) is AppResult.Success)

        val plan = (
            coordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "同名任务点测试",
                selectedChapterIds = setOf("ch1"),
                enabledKinds = setOf("document"),
                workSubmitMode = WorkSubmitMode.REVIEW,
            ) as AppResult.Success
            ).data
        withContext(Dispatchers.Default) {
            withTimeout(REG_WAIT_MS) {
                coordinator.observePlan(plan.planId).first { it?.status == StudyPlanStatus.COMPLETED }
            }
        }

        val snap = db.snapshotDao().getCourse("acc-1", "c_dup", "cl1")!!
        val chapters = StudyPlanCoordinator.decodeChapters(snap.chaptersJson)
        assertEquals(2, snap.totalTaskPoints)
        assertEquals(1, snap.passedTaskPoints)
        assertTrue(chapters.first { it.chapterId == "ch1" }.attachments.first().passed)
        assertTrue(!chapters.first { it.chapterId == "ch2" }.attachments.first().passed)
        assertTrue(!chapters.first { it.chapterId == "ch3" }.attachments.first().passed)
    }

    @Test
    fun `courseDetail selectAll keeps empty when no pending tasks and clears pending overlay on clock rollback`() =
        runTest {
            val initialRow = StudyCourseSnapshotEntity(
                accountId = "acc-1",
                courseId = "c_done",
                clazzId = "cl1",
                cpi = "cp1",
                title = "已完成课",
                teacher = "赵老师",
                coverUrl = "",
                platformState = "active",
                platformModifiedAt = 10L,
                chaptersJson = "[]",
                totalTaskPoints = 0,
                passedTaskPoints = 0,
                syncedAtMs = REG_NOW_MS,
            )
            db.snapshotDao().upsert(initialRow)
            val controlledDao = ControlledSnapshotDao(db.snapshotDao(), initialRow)
            val coordinator = buildCoordinator(dispatchers = RegUnconfinedDispatchers, snapshotDao = controlledDao)
            bridge.cxHandler = { method, _ ->
                when (method) {
                    "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                    "course.discover" ->
                        """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_done",""" +
                            """"class_id":"cl1","cpi":"cp1"},"title":"已完成课","platform_modified_at":10,""" +
                            """"chapters":[{"chapter_id":"ch1","number":"1.1","title":"已完成章节",""" +
                            """"sort_order":1,"attachments":[{"card_index":0,"object_id":"o1",""" +
                            """"task_point_id":"j1","kind":"video","passed":true}]}]}}"""

                    else -> """{"schema_version":"v1","ok":true,"data":{}}"""
                }
            }
            val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_done", "cl1", "cp1", "已完成课")
            val vm = trackVm("detail_done") { CourseDetailViewModel(navKey, coordinator, prefs) }
            val collectJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

            val loaded = awaitRegState(vm.uiState) { !it.isInitializing && !it.isDiscovering && it.chapters.size == 1 }
            assertTrue(loaded.selectedChapterIds.isEmpty())
            vm.selectAllChapters()
            assertTrue(vm.uiState.value.selectedChapterIds.isEmpty())

            // 时钟回拨导致 syncedAtMs 小于 persistedSyncedAtMs，Room 发射新内容仍须清掉 pendingDiscovered
            val rollbackRow = db.snapshotDao().getCourse("acc-1", "c_done", "cl1")!!.copy(
                title = "时钟回拨后新标题",
                syncedAtMs = REG_NOW_MS - 5_000L,
            )
            controlledDao.emit(rollbackRow)
            val updated = awaitRegState(vm.uiState) { it.courseName == "时钟回拨后新标题" }
            assertEquals("时钟回拨后新标题", updated.courseName)
            collectJob.cancel()
        }

    @Test
    fun `studySessionAssembler is fail-closed for stale or unknown generations`() = runTest {
        val provider = MutableCookieSessionProvider()
        val assembler = StudySessionAssembler(provider)
        val oldLease = (assembler.acquireSessionLease("cx_10001") as AppResult.Success).data

        // 账号管理重新登录后 vc3 变更，新请求刷新运行期会话到新一代际
        provider.setVc3("new_vc3")
        val freshLease = (assembler.acquireSessionLease("cx_10001") as AppResult.Success).data
        assertEquals("new_vc3", freshLease.session.cookies.first { it.name == "vc3" }.value)

        // 过期代际、未知代际与非法代际一律 fail-closed 拒写
        val staleUpdated = CxSession(
            cookies = listOf(
                CxCookie("UID", "20002", "chaoxing.com", "/", true, true, 0.0),
                CxCookie("vc3", "stale_rotated", "chaoxing.com", "/", true, true, 0.0),
            ),
            authorizedByUser = true,
        )
        assertFalse(assembler.recordUpdatedSession("cx_10001", staleUpdated, originGeneration = oldLease.generation))
        assertFalse(assembler.recordUpdatedSession("cx_10001", staleUpdated, originGeneration = 0L))
        assertFalse(assembler.recordUpdatedSession("cx_10001", staleUpdated, originGeneration = 999L))
        val afterDirect = (assembler.getOrBuildSession("cx_10001") as AppResult.Success).data
        assertEquals("new_vc3", afterDirect.cookies.first { it.name == "vc3" }.value)
    }

    @Test
    fun `mediaRunner preserves relogin session generation across prepare and step`() = runTest {
        val provider = MutableCookieSessionProvider()
        val assembler = StudySessionAssembler(provider)
        val (mediaRunner, _) = buildRunnersForAssembler(assembler)

        bridge.cxHandler = { method, _ ->
            when (method) {
                "media.prepare" -> {
                    provider.setVc3("relogin_media")
                    runBlocking { assembler.acquireSessionLease("cx_10001") }
                    """{"schema_version":"v1","ok":true,"data":{"duration_sec":10,"current_position_sec":0,""" +
                        """"passed":false,"updated_session":{"cookies":[""" +
                        """{"name":"UID","value":"20002","domain":"chaoxing.com"},""" +
                        """{"name":"vc3","value":"stale_u1","domain":"chaoxing.com"}],"authorized_by_user":true}}}"""
                }
                "media.step" ->
                    """{"schema_version":"v1","ok":true,"data":{"completed":true,"passed":true,""" +
                        """"next_report_after_ms":0,"observation":{"position_seconds":5},""" +
                        """"updated_session":{"cookies":[""" +
                        """{"name":"UID","value":"20002","domain":"chaoxing.com"},""" +
                        """{"name":"vc3","value":"stale_u2","domain":"chaoxing.com"}],"authorized_by_user":true}}}"""
                "task.check" ->
                    """{"schema_version":"v1","ok":true,"data":{"check":{"status":"confirmed","passed":true}}}"""
                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val mediaTask = sampleTask(taskId = "t_media", kind = StudyPlanCoordinator.KIND_VIDEO)
        db.taskDao().upsert(mediaTask)
        assertTrue(mediaRunner.executeMediaTask(mediaTask) is AppResult.Success)
        val afterMedia = (assembler.getOrBuildSession("cx_10001") as AppResult.Success).data
        assertEquals("relogin_media", afterMedia.cookies.first { it.name == "vc3" }.value)
    }

    @Test
    fun `workCoordinator preserves relogin session generation across prepare and commit`() = runTest {
        val provider = MutableCookieSessionProvider()
        val assembler = StudySessionAssembler(provider)
        val (_, workCoord) = buildRunnersForAssembler(assembler)

        val quizTask = sampleTask(
            taskId = "t_quiz",
            kind = StudyPlanCoordinator.KIND_QUIZ,
            status = StudyTaskStatus.WAITING_REVIEW,
            workFingerprint = "fp1",
        )
        db.taskDao().upsert(quizTask)
        db.workDraftDao().upsertAll(listOf(sampleDraft("t_quiz", "fp1")))
        bridge.cxHandler = { method, _ ->
            when (method) {
                "work.prepare_submit" -> {
                    provider.setVc3("relogin_work")
                    runBlocking { assembler.acquireSessionLease("cx_10001") }
                    """{"schema_version":"v1","ok":true,"data":{"already_submitted":false,""" +
                        """"updated_session":{"cookies":[""" +
                        """{"name":"UID","value":"20002","domain":"chaoxing.com"},""" +
                        """{"name":"vc3","value":"stale_work_prep","domain":"chaoxing.com"}],""" +
                        """"authorized_by_user":true}}}"""
                }
                "work.commit_submit" ->
                    """{"schema_version":"v1","ok":true,"data":{"updated_session":{"cookies":[""" +
                        """{"name":"UID","value":"20002","domain":"chaoxing.com"},""" +
                        """{"name":"vc3","value":"stale_work_commit","domain":"chaoxing.com"}],""" +
                        """"authorized_by_user":true}}}"""
                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        assertTrue(workCoord.submitReviewedWork("t_quiz") { AppResult.Success(true) } is AppResult.Success)
        val afterWork = (assembler.getOrBuildSession("cx_10001") as AppResult.Success).data
        assertEquals("relogin_work", afterWork.cookies.first { it.name == "vc3" }.value)
    }

    private fun buildRunnersForAssembler(
        assembler: StudySessionAssembler,
    ): Pair<StudyMediaTaskRunner, StudyWorkCoordinator> {
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, RegNoopCache, json, RegUnconfinedDispatchers)
        val timeProvider = TimeProvider { REG_NOW_MS }
        val storage = StudyPlanStorage(
            db.planDao(),
            db.snapshotDao(),
            db.taskDao(),
            db.runLogDao(),
            prefs,
            timeProvider,
        )
        val accessGuard = StudyAccessGuard(licenseCoordinator, RegGovernanceRepo)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        val fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, RegUnconfinedDispatchers)
        val tikuRepo = TikuRepository(
            db.tikuModelDao(),
            db.tikuCacheDao(),
            TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            RegPlainCipher,
            gateway,
            transport,
            accessGuard,
            json,
            timeProvider,
        )
        val workCoord = StudyWorkCoordinator(
            gateway,
            assembler,
            fontManager,
            tikuRepo,
            accessGuard,
            db.taskDao(),
            db.workDraftDao(),
            json,
            timeProvider,
        )
        return mediaRunner to workCoord
    }

    private fun sampleTask(
        taskId: String,
        kind: String,
        status: String = StudyTaskStatus.RUNNING,
        workFingerprint: String? = null,
    ): StudyTaskEntity = StudyTaskEntity(
        taskId = taskId,
        planId = "p1",
        accountId = "cx_10001",
        courseId = "c1",
        clazzId = "cl1",
        cpi = "cp1",
        chapterId = "ch1",
        chapterTitle = "章1",
        cardIndex = 0,
        objectId = "obj1",
        jobId = "job1",
        kind = kind,
        title = "任务_$taskId",
        status = status,
        durationSec = 10,
        playedSec = 0,
        sortOrder = 0,
        workFingerprint = workFingerprint,
        updatedAtMs = REG_NOW_MS,
    )

    private fun sampleDraft(taskId: String, fingerprint: String): StudyWorkDraftEntity = StudyWorkDraftEntity(
        draftId = "d_$taskId",
        taskId = taskId,
        sheetFingerprint = fingerprint,
        questionId = "q1",
        questionType = "single",
        questionTitle = "题1",
        questionJson = "{}",
        rawAnswer = "A",
        mappedValuesJson = """["A"]""",
        answerSource = "llm",
        cacheEntryId = "",
        totalTokens = 0,
        usageComplete = true,
        errorDetail = "",
        sortOrder = 0,
        updatedAtMs = REG_NOW_MS,
    )

    private class MutableCookieSessionProvider : ChaoxingAccountSessionProvider {
        private var cookies = listOf(
            ChaoxingSessionCookie("uid", "20002", "chaoxing.com", "/", true, true, 0.0),
            ChaoxingSessionCookie("VC3", "old_vc3", "chaoxing.com", "/", true, true, 0.0),
        )
        private val acc = regAccount("cx_10001", "20002", "甲")

        fun setVc3(vc3: String) {
            cookies = listOf(
                ChaoxingSessionCookie("UID", "20002", "chaoxing.com", "/", true, true, 0.0),
                ChaoxingSessionCookie("vc3", vc3, "chaoxing.com", "/", true, true, 0.0),
            )
        }

        override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = MutableStateFlow(listOf(acc))
        override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? =
            acc.takeIf { it.accountId == accountId }

        override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> = cookies
        override suspend fun repairSessionIfPossible(accountId: String): Boolean = false
    }

    private suspend fun seedSnapshot(accountId: String, courseId: String, total: Int, passed: Int, modifiedAt: Long) {
        val oldChapters = """[{"chapter_id":"ch1","number":"1","title":"旧章","sort_order":1,"attachments":[]}]"""
        db.snapshotDao().upsert(
            StudyCourseSnapshotEntity(
                accountId = accountId,
                courseId = courseId,
                clazzId = "cl1",
                cpi = "cp1",
                title = "课程_$courseId",
                teacher = "教师",
                coverUrl = "",
                platformState = "active",
                platformModifiedAt = modifiedAt,
                chaptersJson = oldChapters,
                totalTaskPoints = total,
                passedTaskPoints = passed,
                syncedAtMs = REG_NOW_MS,
            ),
        )
    }
}

private const val REG_NOW_MS = 1_750_000_000_000L
private const val REG_WAIT_MS = 5_000L

private suspend fun <T> awaitRegState(flow: StateFlow<T>, predicate: (T) -> Boolean): T =
    withContext(Dispatchers.Default) {
        withTimeout(REG_WAIT_MS) { flow.first(predicate) }
    }

private fun regAccount(accountId: String, uid: String, name: String): ChaoxingSharedAccount = ChaoxingSharedAccount(
    accountId = accountId,
    uid = uid,
    fid = "1001",
    maskedAccount = "138****0000",
    displayName = name,
    schoolName = "示例大学",
    avatarUrl = "",
    isPrimary = accountId == "acc-1",
    isEnabled = true,
    isSessionActive = true,
)

private class ControlledSnapshotDao(private val delegate: StudySnapshotDao, initial: StudyCourseSnapshotEntity?) :
    StudySnapshotDao by delegate {
    private val flow = MutableStateFlow(initial)

    fun emit(snapshot: StudyCourseSnapshotEntity?) {
        flow.value = snapshot
    }

    override fun observeCourse(
        accountId: String,
        courseId: String,
        clazzId: String,
    ): Flow<StudyCourseSnapshotEntity?> = flow.asStateFlow()
}

private class RegFakeSessionProvider : ChaoxingAccountSessionProvider {
    private val accounts = MutableStateFlow<List<ChaoxingSharedAccount>>(emptyList())

    fun setAccounts(list: List<ChaoxingSharedAccount>) {
        accounts.value = list
    }

    override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = accounts.asStateFlow()

    override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? =
        accounts.value.firstOrNull { it.accountId == accountId }

    override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> {
        val uid = accounts.value.firstOrNull { it.accountId == accountId }?.uid ?: "10001"
        return listOf(ChaoxingSessionCookie("UID", uid, "chaoxing.com", "/", true, true, 0.0))
    }

    override suspend fun repairSessionIfPossible(accountId: String): Boolean = false
}

private class RegProLicenseEngine : LicenseEngine {
    override val state: StateFlow<LicenseState> = MutableStateFlow(
        LicenseState.Unlocked(
            LicenseEntitlement(
                serialId = "PRO-1",
                tier = LicenseTier.PRO,
                grantedScopes = setOf(LicenseEntitlement.WILDCARD_SCOPE),
                maxSubAccounts = 5,
                expiresAtEpochSec = null,
                isOfficialEngine = false,
            ),
        ),
    )

    override suspend fun getDeviceChallenge(): String = "C"

    override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
        Result.failure(UnsupportedOperationException())

    override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

    override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

    override suspend fun clearLicense() = Unit
}

private object RegPlainCipher : TikuSecretCipher {
    override fun encryptApiKey(modelId: String, plainApiKey: String): String = plainApiKey

    override fun decryptApiKey(modelId: String, ciphertext: String): String = ciphertext

    override fun maskApiKey(plainApiKey: String): String = "****"
}

private object RegGovernanceRepo : RemoteGovernanceRepository {
    override val disabledTools: StateFlow<Map<String, String?>> = MutableStateFlow(emptyMap())
    override val latestManifest: StateFlow<UpdateManifest?> = MutableStateFlow(null)

    override fun isToolDisabled(toolId: String): Boolean = false

    override fun disableReason(toolId: String): String? = null

    override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
        AppResult.Failure(DomainError.Unsupported("unused"))

    override suspend fun applyManifest(manifest: UpdateManifest) = Unit
}

private object RegNoopCache : NativeHostCache {
    override fun load(key: String): ByteArray? = null

    override fun store(key: String, entryJson: ByteArray) = Unit
}

private object RegNoopServiceController : StudyForegroundServiceController {
    override fun ensureRunning() = Unit

    override fun stopIfIdle() = Unit
}

private object RegUnconfinedDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
}

private object RegIoDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
}
