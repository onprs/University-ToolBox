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
import io.github.onprs.universitytoolbox.core.database.ToolboxMetadataRepository
import io.github.onprs.universitytoolbox.core.database.entity.AuditLogEntryEntity
import io.github.onprs.universitytoolbox.core.database.entity.FavoriteToolEntity
import io.github.onprs.universitytoolbox.core.database.entity.RecentToolUsageEntity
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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.StudyHubViewModel
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class StudyMultiAccountAndProgressTest {

    private lateinit var context: Context
    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var sessionProvider: IsolationFakeSessionProvider
    private lateinit var licenseCoordinator: LicenseCoordinator
    private lateinit var planCoordinator: StudyPlanCoordinator
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var coordinatorJob: CompletableJob
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        viewModelStore = ViewModelStore()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ChaoxingStudyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bridge = FakeByebyeocsNativeBridge()
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, IsolationNoopCache, json, IsolationDispatchers)
        val prefs = StudyPreferencesRepository(db.preferenceDao())
        val timeProvider = TimeProvider { ISO_NOW_MS }
        sessionProvider = IsolationFakeSessionProvider()
        val assembler = StudySessionAssembler(sessionProvider)
        val fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, IsolationDispatchers)
        val storage = StudyPlanStorage(
            planDao = db.planDao(),
            snapshotDao = db.snapshotDao(),
            taskDao = db.taskDao(),
            runLogDao = db.runLogDao(),
            preferencesRepository = prefs,
            timeProvider = timeProvider,
        )
        licenseCoordinator = LicenseCoordinator(
            licenseEngine = IsolationProLicenseEngine(),
            timeProvider = timeProvider,
        )
        val accessGuard = StudyAccessGuard(licenseCoordinator, IsolationGovernanceRepo)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        val tikuRepo = TikuRepository(
            modelDao = db.tikuModelDao(),
            cacheDao = db.tikuCacheDao(),
            solveAuditor = TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            secretCipher = IsolationPlainCipher,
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
        coordinatorJob = SupervisorJob()
        planCoordinator = StudyPlanCoordinator(
            mediaRunner = mediaRunner,
            workCoordinator = workCoordinator,
            storage = storage,
            accessGuard = accessGuard,
            serviceController = IsolationNoopServiceController,
            appScope = CoroutineScope(coordinatorJob + Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        runBlocking { coordinatorJob.cancelAndJoin() }
        db.close()
        Dispatchers.resetMain()
    }

    private fun createHubViewModel(key: String): StudyHubViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <VM : ViewModel> create(modelClass: Class<VM>): VM {
                @Suppress("UNCHECKED_CAST")
                return StudyHubViewModel(
                    sessionProvider = sessionProvider,
                    planCoordinator = planCoordinator,
                    licenseCoordinator = licenseCoordinator,
                    remoteGovernanceRepository = IsolationGovernanceRepo,
                ) as VM
            }
        }
        return ViewModelProvider(viewModelStore, factory)[key, StudyHubViewModel::class.java]
    }

    @Test
    fun `studyHubViewModel automatically syncs active course progress without opening course detail`() = runTest {
        val discoveredIds = CopyOnWriteArrayList<String>()
        bridge.cxHandler = { method, paramsJson ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.list" ->
                    """{"schema_version":"v1","ok":true,"data":{"courses":[
                        {"course_id":"c_active","class_id":"cl1","cpi":"cp1","title":"数据库系统","platform_state":"active"},
                        {"course_id":"c_closed","class_id":"cl2","cpi":"cp2","title":"已结课课程","platform_state":"closed"}
                    ]}}"""

                "course.discover" -> {
                    val cid = if (paramsJson.contains("c_closed")) "c_closed" else "c_active"
                    discoveredIds.add(cid)
                    """{
                        "schema_version":"v1","ok":true,"data":{
                            "course":{"course_id":"$cid","class_id":"cl1","cpi":"cp1"},
                            "title":"数据库系统","teacher":"李老师","platform_modified_at":300,
                            "chapters":[{
                                "chapter_id":"ch1","number":"1.1","title":"关系代数","sort_order":1,
                                "attachments":[
                                    {"card_index":0,"object_id":"o1","task_point_id":"j1","kind":"video","passed":true},
                                    {"card_index":0,"object_id":"o2","task_point_id":"j2","kind":"video","passed":false}
                                ]
                            }]
                        }
                    }"""
                }

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(listOf(isoAccount("acc-1", "10001", "张三")))

        val vm = createHubViewModel("hub_auto_progress")
        val ready = awaitIsoState(vm.uiState) { state ->
            !state.isSyncingCourses &&
                state.syncingProgressCourseKeys.isEmpty() &&
                state.courses.any { it.courseId == "c_active" && it.totalTaskPoints == 2 }
        }
        val activeCourse = ready.courses.first { it.courseId == "c_active" }
        assertEquals(2, activeCourse.totalTaskPoints)
        assertEquals(1, activeCourse.passedTaskPoints)
        assertEquals(listOf("c_active"), discoveredIds)
    }

    @Test
    fun `studyHubViewModel isolates courses and plans per account and purges dropped courses`() = runTest {
        var acc1CoursesJson = """[
            {"course_id":"c_a1","class_id":"cl1","cpi":"cp1","title":"A账号课程1"},
            {"course_id":"c_a2","class_id":"cl1","cpi":"cp1","title":"A账号退选课"}
        ]"""
        bridge.cxHandler = { method, paramsJson ->
            if (method == "course.list") {
                val payload = if (paramsJson.contains("20002")) {
                    """[{"course_id":"c_b1","class_id":"cl2","cpi":"cp2","title":"B账号课程"}]"""
                } else {
                    acc1CoursesJson
                }
                """{"schema_version":"v1","ok":true,"data":{"courses":$payload}}"""
            } else {
                """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        seedPlan("plan-a", "acc-1", "c_a1", "cl1", "A账号学习计划")
        seedPlan("plan-b", "acc-2", "c_b1", "cl2", "B账号学习计划")
        sessionProvider.setAccounts(
            listOf(isoAccount("acc-1", "10001", "张三"), isoAccount("acc-2", "20002", "李四")),
        )

        val vm = createHubViewModel("hub_isolate")
        val observedStates = CopyOnWriteArrayList<StudyHubUiState>()
        val collectJob = backgroundScope.launch(Dispatchers.Unconfined) {
            vm.uiState.collect { observedStates.add(it) }
        }

        val acc1State = awaitIsoState(vm.uiState) {
            it.selectedAccountId == "acc-1" && !it.isSyncingCourses && it.courses.size == 2 && it.plans.size == 1
        }
        assertEquals(listOf("plan-a"), acc1State.plans.map { it.planId })

        vm.selectAccount("acc-2")
        val acc2State = awaitIsoState(vm.uiState) {
            it.selectedAccountId == "acc-2" &&
                !it.isSyncingCourses &&
                it.courses.any { c -> c.courseId == "c_b1" } &&
                it.plans.any { p -> p.planId == "plan-b" }
        }
        assertEquals(listOf("c_b1"), acc2State.courses.map { it.courseId })
        assertEquals(listOf("plan-b"), acc2State.plans.map { it.planId })

        acc1CoursesJson = """[{"course_id":"c_a1","class_id":"cl1","cpi":"cp1","title":"A账号课程1"}]"""
        vm.selectAccount("acc-1")
        awaitIsoState(vm.uiState) { it.selectedAccountId == "acc-1" && it.courses.all { c -> c.accountId == "acc-1" } }
        vm.syncCourses()
        val refreshedAcc1 = awaitIsoState(vm.uiState) {
            it.selectedAccountId == "acc-1" && !it.isSyncingCourses && it.courses.size == 1
        }
        assertEquals(listOf("c_a1"), refreshedAcc1.courses.map { it.courseId })

        assertTrue(
            observedStates.all { state ->
                val targetId = state.selectedAccountId
                state.courses.all { it.accountId == targetId } && state.plans.all { it.accountId == targetId }
            },
        )
        collectJob.cancel()
    }

    @Test
    fun `studySessionAssembler allows puid or passportUid, rejects foreign uid, and refreshes on cookie update`() =
        runTest {
            val customProvider = object : ChaoxingAccountSessionProvider {
                var cookies: List<ChaoxingSessionCookie> = emptyList()
                var repairCalls = 0
                val account = isoAccount("cx_10001", "20002", "张三")
                override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = MutableStateFlow(listOf(account))
                override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? =
                    account.takeIf { it.accountId == accountId }

                override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> = cookies
                override suspend fun repairSessionIfPossible(accountId: String): Boolean {
                    repairCalls++
                    return false
                }
            }
            val assembler = StudySessionAssembler(customProvider)

            customProvider.cookies = listOf(
                ChaoxingSessionCookie("UID", "20002", "chaoxing.com", "/", true, true, 0.0),
                ChaoxingSessionCookie("vc3", "token_v1", "chaoxing.com", "/", true, true, 0.0),
            )
            val first = assembler.getOrBuildSession("cx_10001")
            assertTrue(first is AppResult.Success)
            assertEquals("token_v1", (first as AppResult.Success).data.cookies.first { it.name == "vc3" }.value)

            customProvider.cookies = listOf(
                ChaoxingSessionCookie("UID", "10001", "chaoxing.com", "/", true, true, 0.0),
                ChaoxingSessionCookie("vc3", "token_v2", "chaoxing.com", "/", true, true, 0.0),
            )
            val refreshed = assembler.getOrBuildSession("cx_10001")
            assertTrue(refreshed is AppResult.Success)
            assertEquals("token_v2", (refreshed as AppResult.Success).data.cookies.first { it.name == "vc3" }.value)

            customProvider.cookies = listOf(
                ChaoxingSessionCookie("UID", "99999", "chaoxing.com", "/", true, true, 0.0),
                ChaoxingSessionCookie("vc3", "token_foreign", "chaoxing.com", "/", true, true, 0.0),
            )
            val mismatched = assembler.getOrBuildSession("cx_10001")
            assertTrue(mismatched is AppResult.Failure)
            assertEquals(1, customProvider.repairCalls)
        }

    @Test
    fun `studyHubViewModel sorts courses by status tier and platform order and cleans null teacher`() = runTest {
        bridge.cxHandler = { method, paramsJson ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.list" ->
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c_done_new","class_id":"cl1","cpi":"cp1","title":"面向对象Java",""" +
                        """"teacher":"null","platform_state":"active"},""" +
                        """{"course_id":"c_zero","class_id":"cl2","cpi":"cp1","title":"创新创业实践",""" +
                        """"teacher":"刘老师","platform_state":"active"},""" +
                        """{"course_id":"c_pending","class_id":"cl3","cpi":"cp1","title":"大学物理实验",""" +
                        """"teacher":"张老师","platform_state":"active"},""" +
                        """{"course_id":"c_done_old","class_id":"cl4","cpi":"cp1","title":"程序设计基础",""" +
                        """"teacher":"崔老师","platform_state":"active"},""" +
                        """{"course_id":"c_closed","class_id":"cl5","cpi":"cp1","title":"中华民族共同体概论",""" +
                        """"teacher":"李老师","platform_state":"closed"}""" +
                        """]}}"""

                "course.discover" -> when {
                    paramsJson.contains("c_done_new") ->
                        discoverSingleChapterJson("c_done_new", "cl1", "面向对象Java", "null", 10, true)

                    paramsJson.contains("c_zero") ->
                        """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_zero",""" +
                            """"class_id":"cl2","cpi":"cp1"},"title":"创新创业实践",""" +
                            """"platform_modified_at":0,"chapters":[]}}"""

                    paramsJson.contains("c_pending") ->
                        """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_pending",""" +
                            """"class_id":"cl3","cpi":"cp1"},"title":"大学物理实验",""" +
                            """"platform_modified_at":20,"chapters":[{"chapter_id":"ch1","number":"1",""" +
                            """"title":"第1章","sort_order":1,"attachments":[""" +
                            """{"card_index":0,"object_id":"o1","task_point_id":"j1",""" +
                            """"kind":"document","passed":false},""" +
                            """{"card_index":0,"object_id":"o2","task_point_id":"j2",""" +
                            """"kind":"video","passed":true}]}]}}"""

                    else ->
                        discoverSingleChapterJson("c_done_old", "cl4", "程序设计基础", "崔老师", 30, true)
                }

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(listOf(isoAccount("acc-1", "10001", "张三")))

        val vm = createHubViewModel("hub_ordered")
        val ready = awaitIsoState(vm.uiState) { state ->
            !state.isSyncingCourses &&
                state.syncingProgressCourseKeys.isEmpty() &&
                state.courses.size == 5 &&
                state.courses
                    .filter { it.platformState != "closed" }
                    .all { it.progressSyncedAtMs > 0L }
        }

        assertEquals(
            listOf("c_pending", "c_done_new", "c_done_old", "c_zero", "c_closed"),
            ready.courses.map { it.courseId },
        )
        assertEquals("", ready.courses.first { it.courseId == "c_done_new" }.teacher)
        assertTrue(ready.courses.first { it.courseId == "c_zero" }.progressSyncedAtMs > 0L)
    }

    @Test
    fun `completing last document task moves course down to completed tier and persists across refresh`() = runTest {
        var docPassedOnServer = false
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.list" ->
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c_xi","class_id":"cl1","cpi":"cp1",""" +
                        """"title":"2026秋-习近平新时代中国特色社会主义思想概论",""" +
                        """"teacher":"王忠春","platform_state":"active"},""" +
                        """{"course_id":"c_other","class_id":"cl2","cpi":"cp1",""" +
                        """"title":"大学物理实验","teacher":"张老师","platform_state":"active"}""" +
                        """]}}"""

                "course.discover" -> discoverSingleChapterJson(
                    courseId = "c_xi",
                    classId = "cl1",
                    title = "2026秋-习近平新时代中国特色社会主义思想概论",
                    teacher = "王忠春",
                    modifiedAt = 100,
                    passed = docPassedOnServer,
                    kind = "document",
                )

                "document.execute" -> {
                    docPassedOnServer = true
                    """{"schema_version":"v1","ok":true,"data":{"completed":true,""" +
                        """"platform_completion":{"status":"confirmed","passed":true,""" +
                        """"source":"chaoxing.document"}}}"""
                }

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(listOf(isoAccount("acc-1", "10001", "张三")))
        val ref = io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef(
            courseId = "c_xi",
            classId = "cl1",
            cpi = "cp1",
        )
        assertTrue(planCoordinator.syncCourses("acc-1") is AppResult.Success)
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertEquals(0, db.snapshotDao().getCourse("acc-1", "c_xi", "cl1")?.passedTaskPoints)
        assertEquals(listOf("c_xi", "c_other"), db.snapshotDao().getByAccount("acc-1").map { it.courseId })

        val plan = (
            planCoordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "2026秋-习近平新时代中国特色社会主义思想概论",
                selectedChapterIds = setOf("ch1"),
                enabledKinds = setOf("document"),
                workSubmitMode = WorkSubmitMode.REVIEW,
            ) as AppResult.Success
            ).data
        withContext(Dispatchers.Default) {
            withTimeout(ISO_WAIT_TIMEOUT_MS) {
                planCoordinator.observePlan(plan.planId).first { it?.status == StudyPlanStatus.COMPLETED }
            }
        }

        val afterComplete = db.snapshotDao().getCourse("acc-1", "c_xi", "cl1")!!
        assertEquals(1, afterComplete.passedTaskPoints)
        assertEquals(1, afterComplete.totalTaskPoints)
        assertEquals(listOf("c_other", "c_xi"), db.snapshotDao().getByAccount("acc-1").map { it.courseId })

        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val afterRefresh = db.snapshotDao().getCourse("acc-1", "c_xi", "cl1")!!
        assertEquals(1, afterRefresh.passedTaskPoints)
        assertEquals(1, afterRefresh.totalTaskPoints)
        assertEquals(listOf("c_other", "c_xi"), db.snapshotDao().getByAccount("acc-1").map { it.courseId })
    }

    @Test
    fun `filteredCourses ignores legacy null teacher placeholder while matching real teacher`() {
        val base = StudyCourseSnapshotEntity(
            accountId = "acc-1",
            courseId = "c1",
            clazzId = "cl1",
            cpi = "cp1",
            title = "面向对象Java",
            teacher = "null",
            coverUrl = "",
            platformState = "active",
            platformModifiedAt = 0L,
            chaptersJson = "[]",
            totalTaskPoints = 0,
            passedTaskPoints = 0,
            syncedAtMs = ISO_NOW_MS,
        )
        val courses = listOf(base, base.copy(courseId = "c2", title = "高等数学", teacher = "王老师"))

        val searchNull = StudyHubUiState(courses = courses, searchQuery = "null")
        assertTrue(searchNull.filteredCourses.isEmpty())

        val searchTeacher = StudyHubUiState(courses = courses, searchQuery = "王老师")
        assertEquals(listOf("c2"), searchTeacher.filteredCourses.map { it.courseId })
    }

    @Test
    fun `diagnostic events rethrow cancellation and emit finish only once under concurrent completion`() = runTest {
        val auditRepo = RecordingMetadataRepository()
        val prefs = StudyPreferencesRepository(db.preferenceDao())
        val timeProvider = TimeProvider { ISO_NOW_MS }
        val storage = StudyPlanStorage(
            planDao = db.planDao(),
            snapshotDao = db.snapshotDao(),
            taskDao = db.taskDao(),
            runLogDao = db.runLogDao(),
            preferencesRepository = prefs,
            timeProvider = timeProvider,
            metadataRepository = auditRepo,
        )

        auditRepo.nextFailure = IllegalStateException("disk full")
        storage.recordDiagnosticEvent("test_non_fatal", "FAILURE", "ignored")
        auditRepo.nextFailure = CancellationException("cancelled")
        val cancelled = runCatching {
            storage.recordDiagnosticEvent("test_cancel", "FAILURE", "must_throw")
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        auditRepo.nextFailure = null

        val coordinator = createAuditCoordinator(storage, prefs, timeProvider)
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> """{"schema_version":"v1","ok":true,"data":{}}"""
                "course.list" ->
                    """{"schema_version":"v1","ok":true,"data":{"courses":[""" +
                        """{"course_id":"c_conc","class_id":"cl1","cpi":"cp1","title":"并发测试课"}]}}"""

                "course.discover" ->
                    """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"c_conc",""" +
                        """"class_id":"cl1","cpi":"cp1"},"title":"并发测试课","platform_modified_at":10,""" +
                        """"chapters":[{"chapter_id":"ch1","number":"1.1","title":"第一章","sort_order":1,""" +
                        """"attachments":[""" +
                        """{"card_index":0,"object_id":"doc1","task_point_id":"job1",""" +
                        """"kind":"document","passed":false},""" +
                        """{"card_index":0,"object_id":"doc2","task_point_id":"job2",""" +
                        """"kind":"document","passed":false}""" +
                        """]}]}}"""

                "document.execute" ->
                    """{"schema_version":"v1","ok":true,"data":{"completed":true,""" +
                        """"platform_completion":{"status":"confirmed","passed":true,""" +
                        """"source":"chaoxing.document"}}}"""

                else -> """{"schema_version":"v1","ok":true,"data":{}}"""
            }
        }
        sessionProvider.setAccounts(listOf(isoAccount("acc-1", "10001", "张三")))
        val ref = io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef(
            courseId = "c_conc",
            classId = "cl1",
            cpi = "cp1",
        )
        assertTrue(coordinator.syncCourses("acc-1") is AppResult.Success)
        assertTrue(coordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val plan = (
            coordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "并发测试课",
                selectedChapterIds = setOf("ch1"),
                enabledKinds = setOf("document"),
                workSubmitMode = WorkSubmitMode.REVIEW,
            ) as AppResult.Success
            ).data
        withContext(Dispatchers.Default) {
            withTimeout(ISO_WAIT_TIMEOUT_MS) {
                coordinator.observePlan(plan.planId).first { it?.status == StudyPlanStatus.COMPLETED }
            }
            withTimeout(ISO_WAIT_TIMEOUT_MS) {
                while (auditRepo.events.none { it.first == "study_plan_finish" }) {
                    delay(10L)
                }
            }
        }

        assertEquals(1, auditRepo.events.count { it.first == "study_sync_courses" && it.second == "SUCCESS" })
        assertEquals(1, auditRepo.events.count { it.first == "study_plan_start" && it.second == "STARTED" })
        assertEquals(1, auditRepo.events.count { it.first == "study_plan_finish" && it.second == "COMPLETED" })
    }

    private fun createAuditCoordinator(
        storage: StudyPlanStorage,
        prefs: StudyPreferencesRepository,
        timeProvider: TimeProvider,
    ): StudyPlanCoordinator {
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, IsolationNoopCache, json, IsolationDispatchers)
        val assembler = StudySessionAssembler(sessionProvider)
        val fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, IsolationDispatchers)
        val accessGuard = StudyAccessGuard(licenseCoordinator, IsolationGovernanceRepo)
        val mediaRunner = StudyMediaTaskRunner(gateway, assembler, storage, json)
        val tikuRepo = TikuRepository(
            modelDao = db.tikuModelDao(),
            cacheDao = db.tikuCacheDao(),
            solveAuditor = TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            secretCipher = IsolationPlainCipher,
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
        return StudyPlanCoordinator(
            mediaRunner = mediaRunner,
            workCoordinator = workCoordinator,
            storage = storage,
            accessGuard = accessGuard,
            serviceController = IsolationNoopServiceController,
            appScope = CoroutineScope(coordinatorJob + Dispatchers.Default),
        )
    }

    private fun discoverSingleChapterJson(
        courseId: String,
        classId: String,
        title: String,
        teacher: String,
        modifiedAt: Long,
        passed: Boolean,
        kind: String = "video",
    ): String = """{"schema_version":"v1","ok":true,"data":{"course":{"course_id":"$courseId",""" +
        """"class_id":"$classId","cpi":"cp1"},"title":"$title","teacher":"$teacher",""" +
        """"platform_modified_at":$modifiedAt,"chapters":[{"chapter_id":"ch1","number":"1.1",""" +
        """"title":"学习明白纸","sort_order":1,"attachments":[{"card_index":0,"object_id":"doc1",""" +
        """"task_point_id":"job1","kind":"$kind","passed":$passed,"passed_known":true}]}]}}"""

    private suspend fun seedPlan(
        planId: String,
        accountId: String,
        courseId: String,
        clazzId: String,
        courseName: String,
    ) {
        db.planDao().upsert(
            StudyPlanEntity(
                planId = planId,
                accountId = accountId,
                courseId = courseId,
                clazzId = clazzId,
                cpi = "cp1",
                courseName = courseName,
                enabledKindsCsv = "video",
                workSubmitMode = WorkSubmitMode.REVIEW,
                status = StudyPlanStatus.PAUSED,
                totalTasks = 4,
                completedTasks = 1,
                createdAtMs = ISO_NOW_MS,
                updatedAtMs = ISO_NOW_MS,
            ),
        )
    }
}

private const val ISO_NOW_MS = 1_750_000_000_000L
private const val ISO_WAIT_TIMEOUT_MS = 5_000L

private suspend fun <T> awaitIsoState(flow: StateFlow<T>, predicate: (T) -> Boolean): T =
    withContext(Dispatchers.Default) {
        withTimeout(ISO_WAIT_TIMEOUT_MS) {
            flow.first(predicate)
        }
    }

private fun isoAccount(accountId: String, uid: String, name: String): ChaoxingSharedAccount = ChaoxingSharedAccount(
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

private class IsolationFakeSessionProvider : ChaoxingAccountSessionProvider {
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

private class IsolationProLicenseEngine : LicenseEngine {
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

private object IsolationPlainCipher : TikuSecretCipher {
    override fun encryptApiKey(modelId: String, plainApiKey: String): String = plainApiKey

    override fun decryptApiKey(modelId: String, ciphertext: String): String = ciphertext

    override fun maskApiKey(plainApiKey: String): String = "****"
}

private object IsolationGovernanceRepo : RemoteGovernanceRepository {
    override val disabledTools: StateFlow<Map<String, String?>> = MutableStateFlow(emptyMap())
    override val latestManifest: StateFlow<UpdateManifest?> = MutableStateFlow(null)

    override fun isToolDisabled(toolId: String): Boolean = false

    override fun disableReason(toolId: String): String? = null

    override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
        AppResult.Failure(DomainError.Unsupported("unused"))

    override suspend fun applyManifest(manifest: UpdateManifest) = Unit
}

private object IsolationNoopCache : NativeHostCache {
    override fun load(key: String): ByteArray? = null

    override fun store(key: String, entryJson: ByteArray) = Unit
}

private object IsolationNoopServiceController : StudyForegroundServiceController {
    override fun ensureRunning() = Unit

    override fun stopIfIdle() = Unit
}

private object IsolationDispatchers : DispatcherProvider {
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
}

private class RecordingMetadataRepository : ToolboxMetadataRepository {
    val events = CopyOnWriteArrayList<Triple<String, String, String>>()

    @Volatile
    var nextFailure: Throwable? = null

    override fun observeFavoriteToolIds(): Flow<Set<String>> = flowOf(emptySet())

    override fun observeFavoriteTools(): Flow<List<FavoriteToolEntity>> = flowOf(emptyList())

    override suspend fun toggleFavorite(toolId: String): Boolean = false

    override suspend fun setFavorite(toolId: String, isFavorite: Boolean) = Unit

    override fun observeRecentToolUsages(limit: Int): Flow<List<RecentToolUsageEntity>> = flowOf(emptyList())

    override suspend fun recordToolUsage(toolId: String) = Unit

    override fun observeAuditLogs(limit: Int): Flow<List<AuditLogEntryEntity>> = flowOf(emptyList())

    override suspend fun logAuditEvent(
        category: String,
        action: String,
        status: String,
        summary: String,
        toolId: String?,
    ) {
        nextFailure?.let { throw it }
        events.add(Triple(action, status, summary))
    }

    override suspend fun exportRedactedAuditText(limit: Int): String = ""

    override suspend fun clearRecentUsages() = Unit

    override suspend fun clearAuditLogs() = Unit

    override suspend fun clearAllHistory() = Unit
}
