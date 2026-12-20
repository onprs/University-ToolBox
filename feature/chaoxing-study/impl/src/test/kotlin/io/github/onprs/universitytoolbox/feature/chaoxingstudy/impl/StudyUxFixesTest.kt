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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudySnapshotDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CacheAndUsageViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailViewModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StudyUxFixesTest {

    private lateinit var context: Context
    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var prefs: StudyPreferencesRepository
    private lateinit var fontManager: SecretFontAssetManager
    private lateinit var tikuRepo: TikuRepository
    private lateinit var planCoordinator: StudyPlanCoordinator
    private lateinit var sessionProvider: MutableFakeSessionProvider
    private lateinit var licenseEngine: MutableProLicenseEngine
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
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, NoopCache, json, UnconfinedDispatchers)
        prefs = StudyPreferencesRepository(db.preferenceDao())
        val timeProvider = TimeProvider { FIXED_NOW_MS }
        sessionProvider = MutableFakeSessionProvider()
        val assembler = StudySessionAssembler(sessionProvider)
        fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, UnconfinedDispatchers)
        val storage = StudyPlanStorage(
            planDao = db.planDao(),
            snapshotDao = db.snapshotDao(),
            taskDao = db.taskDao(),
            runLogDao = db.runLogDao(),
            preferencesRepository = prefs,
            timeProvider = timeProvider,
        )
        licenseEngine = MutableProLicenseEngine()
        licenseCoordinator = LicenseCoordinator(
            licenseEngine = licenseEngine,
            timeProvider = timeProvider,
        )
        val accessGuard = StudyAccessGuard(licenseCoordinator, FakeGovernanceRepo)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        tikuRepo = TikuRepository(
            modelDao = db.tikuModelDao(),
            cacheDao = db.tikuCacheDao(),
            solveAuditor = TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            secretCipher = PlainCipher,
            nativeGateway = gateway,
            hostTransport = transport,
            accessGuard = accessGuard,
            json = json,
            timeProvider = timeProvider,
        )
        val workCoordinator = StudyWorkCoordinator(
            nativeGateway = gateway,
            sessionAssembler = assembler,
            secretFontAssetManager = fontManager,
            tikuRepository = tikuRepo,
            accessGuard = accessGuard,
            taskDao = db.taskDao(),
            draftDao = db.workDraftDao(),
            json = json,
            timeProvider = timeProvider,
        )
        val mainJob = SupervisorJob().also { coordinatorJobs.add(it) }
        planCoordinator = StudyPlanCoordinator(
            mediaRunner = mediaRunner,
            workCoordinator = workCoordinator,
            storage = storage,
            accessGuard = accessGuard,
            serviceController = NoopServiceController,
            appScope = CoroutineScope(mainJob + Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        runBlocking {
            coordinatorJobs.forEach { it.cancelAndJoin() }
        }
        coordinatorJobs.clear()
        File(context.noBackupFilesDir, SecretFontAssetManager.ASSET_DIR_NAME).deleteRecursively()
        db.close()
        Dispatchers.resetMain()
    }

    private inline fun <reified T : ViewModel> trackViewModel(key: String, crossinline create: () -> T): T {
        val factory = object : ViewModelProvider.Factory {
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                @Suppress("UNCHECKED_CAST")
                return create() as VM
            }
        }
        return ViewModelProvider(viewModelStore, factory)[key, T::class.java]
    }

    @Test
    fun `studyHubViewModel auto-syncs courses on startup and on switching account`() = runTest {
        val syncedUids = CopyOnWriteArrayList<String>()
        bridge.cxHandler = { method, paramsJson ->
            if (method == "course.list") {
                val uid = if (paramsJson.contains("uid-2")) "acc-2" else "acc-1"
                syncedUids.add(uid)
                val title = if (uid == "acc-2") "操作系统" else "计算机网络"
                val cid = if (uid == "acc-2") "c200" else "c100"
                """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                    """{"course_id":"$cid","class_id":"cl1","cpi":"cp1","title":"$title"}]}}"""
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(
            listOf(
                sharedAccount("acc-1", "uid-1", "张三"),
                sharedAccount("acc-2", "uid-2", "李四"),
            ),
        )

        val viewModel = trackViewModel("hub_auto") {
            StudyHubViewModel(
                sessionProvider = sessionProvider,
                planCoordinator = planCoordinator,
                licenseCoordinator = licenseCoordinator,
                remoteGovernanceRepository = FakeGovernanceRepo,
            )
        }

        val firstState = awaitState(viewModel.uiState) {
            !it.isSyncingCourses && it.courses.any { c -> c.title == "计算机网络" }
        }
        assertEquals("acc-1", firstState.selectedAccountId)
        assertNull(firstState.statusMessage)
        assertEquals(listOf("acc-1"), syncedUids)

        viewModel.selectAccount("acc-2")
        val secondState = awaitState(viewModel.uiState) {
            !it.isSyncingCourses && it.courses.any { c -> c.title == "操作系统" }
        }
        assertEquals("acc-2", secondState.selectedAccountId)
        assertEquals(listOf("acc-1", "acc-2"), syncedUids)
    }

    @Test
    fun `studyHubViewModel handles async unlock, failure retry and session reactivation`() = runTest {
        licenseEngine.setInitializing()
        val syncCalls = CopyOnWriteArrayList<String>()
        var failFirstAcc1 = true
        bridge.cxHandler = { method, paramsJson ->
            if (method == "course.list") {
                val acc = if (paramsJson.contains("uid-2")) "acc-2" else "acc-1"
                syncCalls.add(acc)
                if (acc == "acc-1" && failFirstAcc1) {
                    failFirstAcc1 = false
                    """{"schema_version":"v1","ok":false,""" +
                        """"error":{"code":"net","class":"transient","message":"超时"}}"""
                } else {
                    val seq = syncCalls.size
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c_$acc","class_id":"cl1","cpi":"cp1","title":"课程_${acc}_$seq"}]}}"""
                }
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(
            listOf(
                sharedAccount("acc-1", "uid-1", "张三", active = true),
                sharedAccount("acc-2", "uid-2", "李四", active = true),
            ),
        )
        val vm = trackViewModel("hub_unlock") {
            StudyHubViewModel(sessionProvider, planCoordinator, licenseCoordinator, FakeGovernanceRepo)
        }
        assertTrue(syncCalls.isEmpty())

        licenseEngine.setUnlockedPro()
        awaitState(vm.uiState) { !it.isSyncingCourses && it.statusMessage == "超时" }
        assertEquals(listOf("acc-1"), syncCalls)

        vm.selectAccount("acc-2")
        awaitState(vm.uiState) { !it.isSyncingCourses && it.courses.any { c -> c.title == "课程_acc-2_2" } }
        vm.selectAccount("acc-1")
        awaitState(vm.uiState) { !it.isSyncingCourses && it.courses.any { c -> c.title == "课程_acc-1_3" } }
        assertEquals(listOf("acc-1", "acc-2", "acc-1"), syncCalls)

        sessionProvider.setAccounts(
            listOf(
                sharedAccount("acc-1", "uid-1", "张三", active = false),
                sharedAccount("acc-2", "uid-2", "李四", active = true),
            ),
        )
        sessionProvider.setAccounts(
            listOf(
                sharedAccount("acc-1", "uid-1", "张三", active = true),
                sharedAccount("acc-2", "uid-2", "李四", active = true),
            ),
        )
        awaitState(vm.uiState) { !it.isSyncingCourses && it.courses.any { c -> c.title == "课程_acc-1_4" } }
        assertEquals(listOf("acc-1", "acc-2", "acc-1", "acc-1"), syncCalls)
    }

    @Test
    fun `studyHubViewModel cancelled sync finally never clears newer sync job state for same account`() = runTest {
        val asyncCoordinator = createAsyncCoordinator()
        val job1Started = CountDownLatch(1)
        val releaseJob1 = CountDownLatch(1)
        val job1Returned = CountDownLatch(1)
        val job3Started = CountDownLatch(1)
        val releaseJob3 = CountDownLatch(1)
        var acc1Calls = 0
        bridge.cxHandler = { method, paramsJson ->
            if (method == "course.list") {
                if (paramsJson.contains("uid-1")) {
                    if (++acc1Calls == 1) {
                        job1Started.countDown()
                        try {
                            releaseJob1.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        } finally {
                            job1Returned.countDown()
                        }
                    } else {
                        job3Started.countDown()
                        releaseJob3.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    }
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c1","class_id":"cl1","cpi":"cp1","title":"A课程"}]}}"""
                } else {
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c2","class_id":"cl2","cpi":"cp2","title":"B课程"}]}}"""
                }
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(
            listOf(
                sharedAccount("acc-1", "uid-1", "张三"),
                sharedAccount("acc-2", "uid-2", "李四"),
            ),
        )

        val vm = trackViewModel("hub_cancel") {
            StudyHubViewModel(sessionProvider, asyncCoordinator, licenseCoordinator, FakeGovernanceRepo)
        }
        val collectorJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }
        assertTrue(job1Started.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        vm.selectAccount("acc-2")
        vm.selectAccount("acc-1")
        assertTrue(job3Started.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))

        releaseJob1.countDown()
        assertTrue(job1Returned.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertTrue(vm.uiState.value.isSyncingCourses)

        releaseJob3.countDown()
        val settled = awaitState(vm.uiState) { !it.isSyncingCourses && it.courses.any { c -> c.title == "A课程" } }
        assertFalse(settled.isSyncingCourses)
        collectorJob.cancel()
    }

    private fun createCoordinator(
        dispatchers: DispatcherProvider = IoDispatchers,
        snapshotDao: StudySnapshotDao = db.snapshotDao(),
    ): StudyPlanCoordinator {
        val gateway = NativeCoreGateway(
            bridge = bridge,
            hostTransport = OkHttpHostTransport(OkHttpClient(), json),
            hostCache = NoopCache,
            json = json,
            dispatchers = dispatchers,
        )
        val storage = StudyPlanStorage(
            planDao = db.planDao(),
            snapshotDao = snapshotDao,
            taskDao = db.taskDao(),
            runLogDao = db.runLogDao(),
            preferencesRepository = prefs,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
        val accessGuard = StudyAccessGuard(licenseCoordinator, FakeGovernanceRepo)
        val assembler = StudySessionAssembler(sessionProvider)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        val workCoord = StudyWorkCoordinator(
            nativeGateway = gateway,
            sessionAssembler = assembler,
            secretFontAssetManager = fontManager,
            tikuRepository = tikuRepo,
            accessGuard = accessGuard,
            taskDao = db.taskDao(),
            draftDao = db.workDraftDao(),
            json = json,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
        val job = SupervisorJob().also { coordinatorJobs.add(it) }
        return StudyPlanCoordinator(
            mediaRunner = mediaRunner,
            workCoordinator = workCoord,
            storage = storage,
            accessGuard = accessGuard,
            serviceController = NoopServiceController,
            appScope = CoroutineScope(job + dispatchers.io),
        )
    }

    private fun createAsyncCoordinator(): StudyPlanCoordinator = createCoordinator(dispatchers = IoDispatchers)

    @Test
    fun `courseDetailViewModel prunes closed selected chapters on refresh so pendingTaskCount stays accurate`() =
        runTest {
            var refreshRound = 0
            bridge.cxHandler = { method, _ ->
                when (method) {
                    "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                    "course.discover" -> {
                        refreshRound++
                        if (refreshRound == 1) CX_TWO_OPEN_CHAPTERS else CX_FIRST_CLOSED_SECOND_OPEN
                    }

                    else -> """{"schema_version":"v1","ok":true,"data":{}}"""
                }
            }
            val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_prune", "cl1", "cp1", "编译原理")
            val vm = trackViewModel("detail_prune") { CourseDetailViewModel(navKey, planCoordinator, prefs) }
            val initial = awaitState(vm.uiState) { !it.isDiscovering && !it.isInitializing && it.chapters.size == 2 }
            // 进入课程后自动显式勾选所有含待完成任务点的章节，与底部数量完全一致
            assertEquals(setOf("ch1", "ch2"), initial.selectedChapterIds)
            assertEquals(2, initial.selectedChapterCount)
            assertEquals(2, initial.pendingTaskCount)
            assertEquals(2, initial.totalTaskPointCount)
            assertEquals(0, initial.passedTaskPointCount)

            // 取消勾选 ch2，仅保留 ch1 选中
            vm.toggleChapter("ch2")
            val selected = awaitState(vm.uiState) { it.selectedChapterIds == setOf("ch1") }
            assertEquals(1, selected.selectedChapterCount)
            assertEquals(1, selected.pendingTaskCount)

            // 刷新后 ch1 已关闭，应从已选集合裁剪且不再隐式回退为全选
            vm.discoverCourse()
            val afterRefresh = awaitState(vm.uiState) {
                !it.isDiscovering && it.chapters.firstOrNull { c -> c.chapterId == "ch1" }?.closed == true
            }
            assertTrue(afterRefresh.selectedChapterIds.isEmpty())
            assertEquals(0, afterRefresh.pendingTaskCount)

            // 点击“全选待完成”仅勾选仍开放且有待完成任务点的 ch2
            vm.selectAllChapters()
            val reselected = awaitState(vm.uiState) { it.selectedChapterIds == setOf("ch2") }
            assertEquals(1, reselected.pendingTaskCount)

            // 点击“清空”后已选与待完成计数同步归零
            vm.clearChapterSelection()
            val cleared = awaitState(vm.uiState) { it.selectedChapterIds.isEmpty() }
            assertEquals(0, cleared.pendingTaskCount)
        }

    @Test
    fun `courseDetailViewModel clears discovering state and exposes chapters or failure detail`() = runTest {
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.discover" ->
                    """{
                        "schema_version":"v1","ok":true,"data":{
                            "course":{"course_id":"c1","class_id":"cl1","cpi":"cp1"},
                            "title":"高等数学","teacher":"张老师","platform_modified_at":12345,
                            "chapters":[{
                                "chapter_id":"ch1","number":"1.1","title":"函数与极限","sort_order":1,
                                "card_indexes":[0],
                                "attachments":[{
                                    "card_index":0,"object_id":"obj1","task_point_id":"job1",
                                    "kind":"video","title":"第一节","passed":false
                                }]
                            }]
                        }
                    }"""

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val navKey = ChaoxingStudyNavKey.CourseDetail(
            accountId = "acc-1",
            courseId = "c1",
            clazzId = "cl1",
            cpi = "cp1",
            courseName = "高等数学",
        )
        val okViewModel = trackViewModel("detail_ok") { CourseDetailViewModel(navKey, planCoordinator, prefs) }
        val loaded = awaitState(okViewModel.uiState) { !it.isDiscovering && it.chapters.isNotEmpty() }
        assertEquals(1, loaded.chapters.size)
        assertEquals(1, loaded.pendingTaskCount)
        assertNull(loaded.discoverError)

        bridge.cxHandler = { method, _ ->
            if (method == "course.discover") {
                """{"schema_version":"v1","ok":false,"error":{"code":"net","class":"transient","message":"课程目录请求超时"}}"""
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val errKey = navKey.copy(courseId = "c_err")
        val errViewModel = trackViewModel("detail_err") { CourseDetailViewModel(errKey, planCoordinator, prefs) }
        val failed = awaitState(errViewModel.uiState) { !it.isDiscovering && it.discoverError != null }
        assertTrue(failed.chapters.isEmpty())
        assertEquals("课程目录请求超时", failed.discoverError)
    }

    @Test
    fun `cacheAndUsageViewModel tracks secretFont lifecycle from ready to released and deleted`() = runTest {
        val assetDir = File(context.noBackupFilesDir, SecretFontAssetManager.ASSET_DIR_NAME).apply { mkdirs() }
        val file = File(assetDir, "secretfont_reference.bin.gz")
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        bridge.fontLoaded = true

        val vm = trackViewModel("cache_font") {
            CacheAndUsageViewModel(tikuRepo, prefs, planCoordinator, fontManager)
        }
        val ready = awaitState(vm.uiState) { it.secretFontState.isStatusReady && it.secretFontState.isDownloaded }
        assertTrue(ready.secretFontState.isLoadedInMemory)

        vm.releaseSecretFontMemory()
        val released = awaitState(vm.uiState) { !it.secretFontState.isLoadedInMemory }
        assertTrue(released.secretFontState.isDownloaded)

        vm.deleteSecretFontAsset()
        val deleted = awaitState(vm.uiState) { !it.secretFontState.isDownloaded }
        assertFalse(deleted.secretFontState.isLoadedInMemory)
        assertFalse(file.exists())
    }

    @Test
    fun `courseDetailViewModel never flashes empty chapters when Room observeCourse lags behind discoverCourse`() =
        runTest {
            val initialEmpty = StudyCourseSnapshotEntity(
                accountId = "acc-1",
                courseId = "c_lag",
                clazzId = "cl1",
                cpi = "cp1",
                title = "数据结构",
                teacher = "王老师",
                coverUrl = "",
                platformState = "active",
                platformModifiedAt = 0L,
                chaptersJson = "[]",
                totalTaskPoints = 0,
                passedTaskPoints = 0,
                syncedAtMs = FIXED_NOW_MS,
            )
            db.snapshotDao().upsert(initialEmpty)
            val laggedDao = LaggedSnapshotDao(db.snapshotDao(), initialEmpty)
            val laggedCoordinator = createCoordinator(dispatchers = UnconfinedDispatchers, snapshotDao = laggedDao)
            bridge.cxHandler = { method, _ ->
                when (method) {
                    "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                    "course.discover" -> CX_TWO_OPEN_CHAPTERS.replace("c_prune", "c_lag")
                    else -> """{"schema_version":"v1","ok":true,"data":{}}"""
                }
            }

            val emitted = CopyOnWriteArrayList<CourseDetailUiState>()
            val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_lag", "cl1", "cp1", "数据结构")
            val vm = trackViewModel("detail_lag") { CourseDetailViewModel(navKey, laggedCoordinator, prefs) }
            val collectJob = backgroundScope.launch(Dispatchers.Unconfined) {
                vm.uiState.collect { emitted.add(it) }
            }

            val readyBeforeRoomEmit = awaitState(vm.uiState) { !it.isInitializing && !it.isDiscovering }
            assertEquals(2, readyBeforeRoomEmit.chapters.size)
            assertTrue(readyBeforeRoomEmit.hasSyncedChapters)
            assertEquals(2, readyBeforeRoomEmit.pendingTaskCount)
            assertTrue(
                emitted.none {
                    !it.isInitializing && !it.isDiscovering && it.discoverError == null && it.chapters.isEmpty()
                },
            )

            val roomRow = db.snapshotDao().getCourse("acc-1", "c_lag", "cl1")!!
            laggedDao.emitCourse(roomRow)
            assertEquals(2, vm.uiState.value.chapters.size)

            val updatedRow = roomRow.copy(
                chaptersJson = roomRow.chaptersJson.replaceFirst("\"passed\":false", "\"passed\":true"),
                passedTaskPoints = 1,
                syncedAtMs = FIXED_NOW_MS + 1_000L,
            )
            laggedDao.emitCourse(updatedRow)
            val reflected = awaitState(vm.uiState) { it.pendingTaskCount == 1 }
            assertEquals(1, reflected.pendingTaskCount)
            collectJob.cancel()
        }

    @Test
    fun `courseDetailViewModel clears pending snapshot on fast Room emit so delete and empty update apply`() = runTest {
        val fastDao = LaggedSnapshotDao(db.snapshotDao(), initial = null, autoEmitOnUpsert = true)
        val fastCoordinator = createCoordinator(dispatchers = UnconfinedDispatchers, snapshotDao = fastDao)
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.discover" -> CX_TWO_OPEN_CHAPTERS.replace("c_prune", "c_fast")
                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_fast", "cl1", "cp1", "编译原理")
        val vm = trackViewModel("detail_fast") { CourseDetailViewModel(navKey, fastCoordinator, prefs) }
        val collectJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        awaitState(vm.uiState) { !it.isInitializing && !it.isDiscovering && it.chapters.size == 2 }
        db.snapshotDao().deleteByAccount("acc-1")
        fastDao.emitCourse(null)
        awaitState(vm.uiState) { it.chapters.isEmpty() }

        // 活跃订阅且 baseline == null 时触发快发射，紧接删库发射 null 验证 lastObserved CAS 已清空 pending
        awaitDiscoverCompleted(vm)
        db.snapshotDao().deleteByAccount("acc-1")
        fastDao.emitCourse(null)
        val afterFastEmitDelete = awaitState(vm.uiState) { it.chapters.isEmpty() }
        assertTrue(afterFastEmitDelete.chapters.isEmpty())

        awaitDiscoverCompleted(vm)
        val roomRow = db.snapshotDao().getCourse("acc-1", "c_fast", "cl1")!!
        fastDao.emitCourse(
            roomRow.copy(
                chaptersJson = "[]",
                totalTaskPoints = 0,
                passedTaskPoints = 0,
                syncedAtMs = FIXED_NOW_MS + 2_000L,
            ),
        )
        val afterCleared = awaitState(vm.uiState) { it.chapters.isEmpty() }
        assertTrue(afterCleared.chapters.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `courseDetailViewModel clears pending snapshot on same-timestamp identical refresh`() = runTest {
        val dao = LaggedSnapshotDao(db.snapshotDao(), initial = null, autoEmitOnUpsert = true)
        val coordinator = createCoordinator(dispatchers = UnconfinedDispatchers, snapshotDao = dao)
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.discover" -> CX_TWO_OPEN_CHAPTERS.replace("c_prune", "c_same")
                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_same", "cl1", "cp1", "编译原理")
        val vm = trackViewModel("detail_same") { CourseDetailViewModel(navKey, coordinator, prefs) }
        val collectJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        awaitState(vm.uiState) { !it.isInitializing && !it.isDiscovering && it.chapters.size == 2 }
        // 同时间戳且内容完全一致的刷新，MutableStateFlow 去重不会重发 onEach
        awaitDiscoverCompleted(vm)

        // 以相同时间戳 FIXED_NOW_MS 发出空章节快照，验证 pendingDiscovered 已在 syncState.update 时清空
        val row = db.snapshotDao().getCourse("acc-1", "c_same", "cl1")!!
        dao.emitCourse(row.copy(chaptersJson = "[]", syncedAtMs = FIXED_NOW_MS))
        assertTrue(awaitState(vm.uiState) { it.chapters.isEmpty() }.chapters.isEmpty())

        awaitDiscoverCompleted(vm)
        db.snapshotDao().deleteByAccount("acc-1")
        dao.emitCourse(null)
        assertTrue(awaitState(vm.uiState) { it.chapters.isEmpty() }.chapters.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `courseDetailViewModel resets custom chapter selection after plan creation succeeds`() = runTest {
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.discover" -> CX_TWO_OPEN_DOCUMENT_CHAPTERS
                "document.execute" ->
                    """{"schema_version":"v1","ok":true,"data":{"completed":true,""" +
                        """"platform_completion":{"status":"confirmed","passed":true,""" +
                        """"source":"chaoxing.document"}}}"""

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(listOf(sharedAccount("acc-1", "uid-1", "张三")))
        val navKey = ChaoxingStudyNavKey.CourseDetail("acc-1", "c_reset_sel", "cl1", "cp1", "操作系统")
        val vm = trackViewModel("detail_reset_sel") { CourseDetailViewModel(navKey, planCoordinator, prefs) }
        val collectJob = backgroundScope.launch(Dispatchers.Unconfined) { vm.uiState.collect {} }

        val initial = awaitState(vm.uiState) { !it.isInitializing && !it.isDiscovering && it.chapters.size == 2 }
        assertEquals(setOf("ch1", "ch2"), initial.selectedChapterIds)

        // 用户自定义仅勾选 ch1
        vm.toggleChapter("ch2")
        awaitState(vm.uiState) { it.selectedChapterIds == setOf("ch1") }

        var createdPlanId: String? = null
        vm.createAndStartPlan { createdPlanId = it }

        // ch1 执行完成后，已选章节自动更新为剩余待完成的 ch2，避免停留在已完成章节
        val afterPlan = awaitState(vm.uiState) {
            createdPlanId != null && it.passedTaskPointCount == 1 && it.selectedChapterIds == setOf("ch2")
        }
        assertEquals(1, afterPlan.pendingTaskCount)
        assertEquals(setOf("ch2"), afterPlan.selectedChapterIds)
        collectJob.cancel()
    }

    private suspend fun awaitDiscoverCompleted(vm: CourseDetailViewModel) {
        vm.clearMessage()
        awaitState(vm.uiState) { it.statusMessage == null }
        vm.discoverCourse()
        awaitState(vm.uiState) { !it.isDiscovering && it.statusMessage != null && it.chapters.size == 2 }
    }
}

private const val FIXED_NOW_MS = 1_750_000_000_000L
private const val WAIT_TIMEOUT_MS = 5_000L
private const val CX_TWO_OPEN_CHAPTERS = """{
    "schema_version":"v1","ok":true,"data":{
        "course":{"course_id":"c_prune","class_id":"cl1","cpi":"cp1"},
        "title":"编译原理","teacher":"周老师","platform_modified_at":100,
        "chapters":[
            {"chapter_id":"ch1","number":"1.1","title":"词法分析","sort_order":1,"closed":false,
             "attachments":[{"card_index":0,"object_id":"o1","task_point_id":"j1","kind":"video","passed":false}]},
            {"chapter_id":"ch2","number":"1.2","title":"语法分析","sort_order":2,"closed":false,
             "attachments":[{"card_index":0,"object_id":"o2","task_point_id":"j2","kind":"video","passed":false}]}
        ]
    }
}"""
private const val CX_FIRST_CLOSED_SECOND_OPEN = """{
    "schema_version":"v1","ok":true,"data":{
        "course":{"course_id":"c_prune","class_id":"cl1","cpi":"cp1"},
        "title":"编译原理","teacher":"周老师","platform_modified_at":200,
        "chapters":[
            {"chapter_id":"ch1","number":"1.1","title":"词法分析","sort_order":1,"closed":true,
             "attachments":[{"card_index":0,"object_id":"o1","task_point_id":"j1","kind":"video","passed":false}]},
            {"chapter_id":"ch2","number":"1.2","title":"语法分析","sort_order":2,"closed":false,
             "attachments":[{"card_index":0,"object_id":"o2","task_point_id":"j2","kind":"video","passed":false}]}
        ]
    }
}"""
private const val CX_TWO_OPEN_DOCUMENT_CHAPTERS = """{
    "schema_version":"v1","ok":true,"data":{
        "course":{"course_id":"c_reset_sel","class_id":"cl1","cpi":"cp1"},
        "title":"操作系统","teacher":"陈老师","platform_modified_at":100,
        "chapters":[
            {"chapter_id":"ch1","number":"1.1","title":"进程管理","sort_order":1,"closed":false,
             "attachments":[{"card_index":0,"object_id":"o1","task_point_id":"j1","kind":"document","passed":false}]},
            {"chapter_id":"ch2","number":"1.2","title":"内存管理","sort_order":2,"closed":false,
             "attachments":[{"card_index":0,"object_id":"o2","task_point_id":"j2","kind":"document","passed":false}]}
        ]
    }
}"""

private suspend fun <T> awaitState(flow: StateFlow<T>, predicate: (T) -> Boolean): T =
    withContext(Dispatchers.Default) {
        withTimeout(WAIT_TIMEOUT_MS) {
            flow.first(predicate)
        }
    }

private fun sharedAccount(
    accountId: String,
    uid: String,
    name: String,
    active: Boolean = true,
): ChaoxingSharedAccount = ChaoxingSharedAccount(
    accountId = accountId,
    uid = uid,
    fid = "1001",
    maskedAccount = "138****0000",
    displayName = name,
    schoolName = "示例大学",
    avatarUrl = "",
    isPrimary = accountId == "acc-1",
    isEnabled = true,
    isSessionActive = active,
)

private class LaggedSnapshotDao(
    private val delegate: StudySnapshotDao,
    initial: StudyCourseSnapshotEntity?,
    private val autoEmitOnUpsert: Boolean = false,
) : StudySnapshotDao by delegate {
    private val courseFlow = MutableStateFlow(initial)

    fun emitCourse(snapshot: StudyCourseSnapshotEntity?) {
        courseFlow.value = snapshot
    }

    override suspend fun upsert(snapshot: StudyCourseSnapshotEntity) {
        delegate.upsert(snapshot)
        if (autoEmitOnUpsert) {
            courseFlow.value = snapshot
        }
    }

    override fun observeCourse(
        accountId: String,
        courseId: String,
        clazzId: String,
    ): Flow<StudyCourseSnapshotEntity?> = courseFlow.asStateFlow()
}

private class MutableFakeSessionProvider : ChaoxingAccountSessionProvider {
    private val accounts = MutableStateFlow<List<ChaoxingSharedAccount>>(emptyList())

    fun setAccounts(list: List<ChaoxingSharedAccount>) {
        accounts.value = list
    }

    override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = accounts.asStateFlow()

    override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? =
        accounts.value.firstOrNull { it.accountId == accountId }

    override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> {
        val uid = accounts.value.firstOrNull { it.accountId == accountId }?.uid ?: "uid-1"
        return listOf(ChaoxingSessionCookie("UID", uid, "chaoxing.com", "/", true, true, 0.0))
    }

    override suspend fun repairSessionIfPossible(accountId: String): Boolean = false
}

private class MutableProLicenseEngine : LicenseEngine {
    private val mutableState = MutableStateFlow<LicenseState>(proUnlockedState())
    override val state: StateFlow<LicenseState> = mutableState.asStateFlow()

    fun setInitializing() {
        mutableState.value = LicenseState.Initializing
    }

    fun setUnlockedPro() {
        mutableState.value = proUnlockedState()
    }

    override suspend fun getDeviceChallenge(): String = "C"

    override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
        Result.failure(UnsupportedOperationException())

    override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

    override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

    override suspend fun clearLicense() = Unit

    private fun proUnlockedState(): LicenseState = LicenseState.Unlocked(
        LicenseEntitlement(
            serialId = "PRO-1",
            tier = LicenseTier.PRO,
            grantedScopes = setOf(LicenseEntitlement.WILDCARD_SCOPE),
            maxSubAccounts = 5,
            expiresAtEpochSec = null,
            isOfficialEngine = false,
        ),
    )
}

private object PlainCipher : TikuSecretCipher {
    override fun encryptApiKey(modelId: String, plainApiKey: String): String = plainApiKey

    override fun decryptApiKey(modelId: String, ciphertext: String): String = ciphertext

    override fun maskApiKey(plainApiKey: String): String = "****"
}

private object FakeGovernanceRepo : RemoteGovernanceRepository {
    override val disabledTools: StateFlow<Map<String, String?>> = MutableStateFlow(emptyMap())
    override val latestManifest: StateFlow<UpdateManifest?> = MutableStateFlow(null)

    override fun isToolDisabled(toolId: String): Boolean = false

    override fun disableReason(toolId: String): String? = null

    override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
        AppResult.Failure(DomainError.Unsupported("unused"))

    override suspend fun applyManifest(manifest: UpdateManifest) = Unit
}

private object NoopCache : NativeHostCache {
    override fun load(key: String): ByteArray? = null

    override fun store(key: String, entryJson: ByteArray) = Unit
}

private object NoopServiceController : StudyForegroundServiceController {
    override fun ensureRunning() = Unit

    override fun stopIfIdle() = Unit
}

private object UnconfinedDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
}

private object IoDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.IO
    override val default: CoroutineDispatcher = Dispatchers.Default
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
}
