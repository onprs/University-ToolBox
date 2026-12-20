package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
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
import io.github.onprs.universitytoolbox.core.license.api.LockReason
import io.github.onprs.universitytoolbox.core.update.RemoteGovernanceRepository
import io.github.onprs.universitytoolbox.core.update.UpdateManifest
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingAccountSessionProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSessionCookie
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingSharedAccount
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxCourseRef
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferenceEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.DynamicConcurrencyGate
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetManager
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyAccessGuard
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundServiceController
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyMediaTaskRunner
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanStorage
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudySessionAssembler
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyWorkCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuModelDraft
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuSolveAuditor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StudyPlanAndWorkCoordinatorTest {

    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var tikuRepo: TikuRepository
    private lateinit var workCoordinator: StudyWorkCoordinator
    private lateinit var planCoordinator: StudyPlanCoordinator
    private lateinit var coordinatorJob: CompletableJob
    private lateinit var fakeSessionProvider: FakeSessionProvider
    private lateinit var licenseEngine: MutableProLicenseEngine
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ChaoxingStudyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bridge = FakeByebyeocsNativeBridge()
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, NoopCache, json, UnconfinedDispatchers)
        val prefs = StudyPreferencesRepository(db.preferenceDao())
        val timeProvider = TimeProvider { FIXED_NOW_MS }
        fakeSessionProvider = FakeSessionProvider()
        val assembler = StudySessionAssembler(fakeSessionProvider)
        val fontManager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, UnconfinedDispatchers)
        val storage = StudyPlanStorage(
            planDao = db.planDao(),
            snapshotDao = db.snapshotDao(),
            taskDao = db.taskDao(),
            runLogDao = db.runLogDao(),
            preferencesRepository = prefs,
            timeProvider = timeProvider,
        )
        licenseEngine = MutableProLicenseEngine()
        val accessGuard = StudyAccessGuard(
            licenseCoordinator = LicenseCoordinator(
                licenseEngine = licenseEngine,
                timeProvider = TimeProvider { FIXED_NOW_MS },
            ),
            remoteGovernanceRepository = FakeGovernanceRepo,
        )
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
        workCoordinator = StudyWorkCoordinator(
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
            serviceController = NoopServiceController,
            appScope = CoroutineScope(coordinatorJob + Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        runBlocking { coordinatorJob.cancelAndJoin() }
        db.close()
    }

    @Test
    fun `discoverCourse passes structure hint on second sync and executes document plus quiz review`() = runTest {
        tikuRepo.saveModel(defaultModelDraft())
        var seenHint = false
        installFullWorkflowMocks(onHintSeen = { seenHint = true })

        val ref = CxCourseRef("c1", "cl1", "cp1")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertTrue(seenHint)

        val planRes = planCoordinator.createAndStartPlan(
            accountId = "acc-1",
            courseRef = ref,
            courseName = "高等数学",
            selectedChapterIds = setOf("ch1"),
            enabledKinds = setOf("document", "quiz"),
            workSubmitMode = WorkSubmitMode.REVIEW,
        )
        assertTrue(planRes is AppResult.Success)
        val plan = (planRes as AppResult.Success).data
        awaitPlanSettled(plan.planId)
        val tasks = db.taskDao().getByPlan(plan.planId)
        assertEquals(StudyTaskStatus.COMPLETED, tasks.first { it.kind == "document" }.status)
        val afterDocSnap = db.snapshotDao().getCourse("acc-1", "c1", "cl1")
        assertEquals(2, afterDocSnap?.totalTaskPoints)
        assertEquals(1, afterDocSnap?.passedTaskPoints)

        val quizTask = tasks.first { it.kind == "quiz" }
        assertEquals(StudyTaskStatus.WAITING_REVIEW, quizTask.status)

        val submitRes = planCoordinator.submitReviewedWork(quizTask.taskId)
        assertTrue(submitRes is AppResult.Success)
        assertEquals(StudyTaskStatus.SUBMISSION_UNKNOWN, db.taskDao().getById(quizTask.taskId)?.status)
        assertTrue(planCoordinator.submitReviewedWork(quizTask.taskId) is AppResult.Failure)

        val verifyRes = planCoordinator.verifyTaskStatus(quizTask.taskId)
        assertTrue(verifyRes is AppResult.Success && verifyRes.data)
        assertEquals(StudyTaskStatus.COMPLETED, db.taskDao().getById(quizTask.taskId)?.status)
        assertEquals(StudyPlanStatus.COMPLETED, db.planDao().getById(plan.planId)?.status)
        val afterAllSnap = db.snapshotDao().getCourse("acc-1", "c1", "cl1")
        assertEquals(2, afterAllSnap?.totalTaskPoints)
        assertEquals(2, afterAllSnap?.passedTaskPoints)
    }

    @Test
    fun `cxError decodes Go protocol message field instead of leaking internal error code`() = runTest {
        bridge.cxHandler = { _, _ ->
            """{
                "schema_version":"v1","ok":false,
                "error":{
                    "code":"secretfont.reference_missing",
                    "class":"capability_missing",
                    "message":"尚未加载字形参考库",
                    "retryable":false,
                    "details":{"asset":"secretfont_reference.bin.gz"}
                }
            }"""
        }
        val res = planCoordinator.syncCourses("acc-1")
        assertTrue(res is AppResult.Failure)
        val parsed = StudyNativeErrorCodec.decode((res as AppResult.Failure).error.message)
        assertEquals("capability_missing", parsed.failureClass)
        assertEquals("secretfont.reference_missing", parsed.code)
        assertEquals("尚未加载字形参考库", parsed.detail)
    }

    @Test
    fun `media execution sends end event 4 and resume always prepares fresh media plan`() = runTest {
        val prepareCalls = AtomicInteger(0)
        val stepEvents = mutableListOf<Int>()
        var failFirstStep = true

        bridge.cxHandler = { method, paramsJson ->
            when (method) {
                "course.discover" -> CX_VIDEO_DISCOVER_OK
                "media.prepare" -> {
                    prepareCalls.incrementAndGet()
                    CX_MEDIA_PREPARE_OK
                }

                "media.step" -> {
                    val event = json.parseToJsonElement(paramsJson).jsonObject["event"]?.jsonPrimitive?.int ?: -1
                    stepEvents.add(event)
                    if (failFirstStep) {
                        failFirstStep = false
                        """{"schema_version":"v1","ok":false,"error":""" +
                            """{"code":"media.budget_exceeded","class":"timeout","message":"媒体上报窗口已过期"}}"""
                    } else if (event == EVENT_END) {
                        CX_MEDIA_STEP_END_OK
                    } else {
                        CX_MEDIA_STEP_DONE_OK
                    }
                }

                "task.check" -> CX_MOCK_RESPONSES.getValue("task.check")
                else -> CX_EMPTY_OK
            }
        }

        val ref = CxCourseRef("c2", "cl2", "cp2")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val plan = (
            planCoordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "线性代数",
                selectedChapterIds = setOf("ch_v1"),
                enabledKinds = setOf("video"),
                workSubmitMode = WorkSubmitMode.REVIEW,
            ) as AppResult.Success
            ).data
        awaitPlanSettled(plan.planId)
        assertEquals(StudyTaskStatus.FAILED, db.taskDao().getByPlan(plan.planId).single().status)
        assertEquals(1, prepareCalls.get())

        // 点击恢复后必须重新调用 media.prepare 生成全新 MediaPlan，并补发 event = 4
        assertTrue(planCoordinator.resumePlan(plan.planId) is AppResult.Success)
        awaitPlanSettled(plan.planId)
        assertEquals(2, prepareCalls.get())
        assertTrue(EVENT_END in stepEvents)
        assertEquals(StudyTaskStatus.COMPLETED, db.taskDao().getByPlan(plan.planId).single().status)
    }

    @Test
    fun `quiz post-submit verification failure transitions to SUBMISSION_UNKNOWN instead of VERIFYING`() = runTest {
        tikuRepo.saveModel(defaultModelDraft())
        bridge.cxHandler = { method, _ ->
            when (method) {
                "work.commit_submit" -> """{"schema_version":"v1","ok":true,"data":{"submitted":true}}"""
                "task.check" ->
                    """{"schema_version":"v1","ok":false,"error":""" +
                        """{"code":"net_err","class":"network","message":"核验网络中断"}}"""
                else -> CX_MOCK_RESPONSES[method] ?: CX_EMPTY_OK
            }
        }
        bridge.tikuHandler = { rawReq ->
            val method = json.parseToJsonElement(rawReq).jsonObject["method"]?.jsonPrimitive?.content
            TIKU_MOCK_RESPONSES[method] ?: """{"api_version":"v1","ok":true,"data":{}}"""
        }

        val ref = CxCourseRef("c1", "cl1", "cp1")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val plan = (
            planCoordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "高等数学",
                selectedChapterIds = setOf("ch1"),
                enabledKinds = setOf("quiz"),
                workSubmitMode = WorkSubmitMode.AUTO,
            ) as AppResult.Success
            ).data
        awaitPlanSettled(plan.planId)

        val quizTask = db.taskDao().getByPlan(plan.planId).single()
        assertEquals(StudyTaskStatus.SUBMISSION_UNKNOWN, quizTask.status)
        assertTrue(quizTask.failureDetail.contains("核验网络中断"))
    }

    @Test
    fun `license revocation pauses running plan and blocks subsequent work operations`() = runTest {
        val gate = CompletableDeferred<Unit>()
        bridge.cxHandler = { method, _ ->
            when (method) {
                "course.discover" -> CX_VIDEO_DISCOVER_OK
                "media.prepare" -> {
                    gate.complete(Unit)
                    CX_MEDIA_PREPARE_OK
                }

                "media.step" -> {
                    """{"schema_version":"v1","ok":true,"data":{"completed":false,"passed":false,""" +
                        """"next_report_after_ms":10000,"observation":{"position_seconds":10}}}"""
                }

                else -> CX_EMPTY_OK
            }
        }
        val ref = CxCourseRef("c2", "cl2", "cp2")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val plan = (
            planCoordinator.createAndStartPlan(
                accountId = "acc-1",
                courseRef = ref,
                courseName = "线性代数",
                selectedChapterIds = setOf("ch_v1"),
                enabledKinds = setOf("video"),
                workSubmitMode = WorkSubmitMode.REVIEW,
            ) as AppResult.Success
            ).data
        withContext(Dispatchers.Default) { withTimeout(PLAN_WAIT_TIMEOUT_MS) { gate.await() } }

        licenseEngine.setLocked()
        awaitPlanSettled(plan.planId)
        assertEquals(StudyPlanStatus.PAUSED, db.planDao().getById(plan.planId)?.status)

        val requeryRes = workCoordinator.requeryDraftQuestion("any-draft")
        assertTrue(requeryRes is AppResult.Failure && requeryRes.error is DomainError.Unauthorized)
    }

    @Test
    fun `dynamicConcurrencyGate hot-expands limit immediately for queued waiters`() = runTest {
        val gate = DynamicConcurrencyGate(initialLimit = 1)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()

        val job1 = async(Dispatchers.Default) {
            gate.withPermit {
                firstEntered.complete(Unit)
                releaseFirst.await()
            }
        }
        withContext(Dispatchers.Default) { withTimeout(PLAN_WAIT_TIMEOUT_MS) { firstEntered.await() } }

        val job2 = async(Dispatchers.Default) {
            gate.withPermit {
                secondEntered.complete(Unit)
            }
        }
        assertFalse(secondEntered.isCompleted)

        // 热扩容为 2，排队中的 job2 必须在 job1 尚未释放时立即获得配额
        gate.updateLimit(2)
        withContext(Dispatchers.Default) { withTimeout(PLAN_WAIT_TIMEOUT_MS) { secondEntered.await() } }
        assertTrue(secondEntered.isCompleted)

        releaseFirst.complete(Unit)
        job1.await()
        job2.await()
    }

    @Test
    fun `identity_invalid triggers automatic session repair and retries`() = runTest {
        var calls = 0
        bridge.cxHandler = { method, _ ->
            if (method == "course.list") {
                calls++
                if (calls == 1) CX_EXPIRED_ERROR else CX_COURSE_LIST_OK
            } else {
                CX_EMPTY_OK
            }
        }
        val res = planCoordinator.syncCourses("acc-1")
        assertTrue(res is AppResult.Success)
        assertEquals(1, fakeSessionProvider.repairCount)
        assertEquals(2, calls)
    }

    @Test
    fun `v0_2_0 pacing keeps chapter concurrency and hint preserves card indexes and empty chapters`() = runTest {
        var secondDiscoverParams: String? = null
        var discoverCount = 0
        bridge.cxHandler = { method, paramsJson ->
            when (method) {
                "engine.update_pacing" -> CX_MOCK_RESPONSES.getValue("engine.update_pacing")
                "course.discover" -> {
                    discoverCount++
                    if (discoverCount == 2) secondDiscoverParams = paramsJson
                    CX_DISCOVER_WITH_CARD_INDEXES_AND_EMPTY_CHAPTER
                }

                else -> CX_EMPTY_OK
            }
        }

        val ref = CxCourseRef("c_v2", "cl_v2", "cp_v2")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val initPacing = json.parseToJsonElement(bridge.lastCxCreateConfigJson.orEmpty())
            .jsonObject["pacing"]!!.jsonObject
        assertEquals(EXPECTED_CHAPTER_CONCURRENCY, initPacing["chapter_concurrency"]!!.jsonPrimitive.int)
        assertEquals(EXPECTED_INTERVAL_MS, initPacing["request_interval_ms"]!!.jsonPrimitive.long)
        assertEquals(EXPECTED_REQUEST_BURST, initPacing["request_burst"]!!.jsonPrimitive.int)

        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        val hintIndexes = json.parseToJsonElement(secondDiscoverParams.orEmpty())
            .jsonObject["hint"]!!.jsonObject["indexes"]!!.jsonObject
        assertEquals(listOf(0, 2), hintIndexes["ch_cards"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(emptyList<Int>(), hintIndexes["ch_empty"]!!.jsonArray.map { it.jsonPrimitive.int })

        assertTrue(
            planCoordinator.updateRuntimeSettings(
                StudyRuntimeSettings(perAccountConcurrency = 2, requestIntervalMs = 60L),
            ) is AppResult.Success,
        )
        val pacingParams = bridge.cxCalls.last { it.first == "engine.update_pacing" }.second
        val updatedPacing = json.parseToJsonElement(pacingParams).jsonObject
        assertEquals(EXPECTED_CHAPTER_CONCURRENCY, updatedPacing["chapter_concurrency"]!!.jsonPrimitive.int)
        assertEquals(60L, updatedPacing["request_interval_ms"]!!.jsonPrimitive.long)
        assertEquals(EXPECTED_REQUEST_BURST, updatedPacing["request_burst"]!!.jsonPrimitive.int)
    }

    @Test
    fun `concurrent syncCourses and discoverCourse preserve metadata and chapters without clobbering`() = runTest {
        val discoverStarted = CompletableDeferred<Unit>()
        val allowDiscoverFinish = CompletableDeferred<Unit>()
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> CX_MOCK_RESPONSES.getValue("engine.update_pacing")
                "course.list" ->
                    """{"schema_version":"v1","ok":true,"data":{"courses":[{""" +
                        """"course_id":"c_race","class_id":"cl_race","cpi":"cp_race",""" +
                        """"title":"操作系统","teacher":"陈老师","cover_url":"https://p.chaoxing.com/c.jpg"}]}}"""

                "course.discover" -> {
                    discoverStarted.complete(Unit)
                    while (!allowDiscoverFinish.isCompleted) {
                        Thread.sleep(10L)
                    }
                    """{
                        "schema_version":"v1","ok":true,"data":{
                            "course":{"course_id":"c_race","class_id":"cl_race","cpi":"cp_race"},
                            "title":"","teacher":"","platform_modified_at":555555,
                            "chapters":[{
                                "chapter_id":"ch_r1","number":"1.1","title":"进程","sort_order":1,
                                "card_indexes":[0],
                                "attachments":[{
                                    "card_index":0,"object_id":"o1","task_point_id":"j1",
                                    "kind":"video","title":"视频","passed":false
                                }]
                            }]
                        }
                    }"""
                }

                else -> CX_EMPTY_OK
            }
        }

        val ref = CxCourseRef("c_race", "cl_race", "cp_race")
        val discoverDeferred = async(Dispatchers.Default) { planCoordinator.discoverCourse("acc-1", ref) }
        withContext(Dispatchers.Default) { withTimeout(PLAN_WAIT_TIMEOUT_MS) { discoverStarted.await() } }

        assertTrue(planCoordinator.syncCourses("acc-1") is AppResult.Success)
        allowDiscoverFinish.complete(Unit)
        assertTrue(discoverDeferred.await() is AppResult.Success)

        val afterDiscover = db.snapshotDao().getCourse("acc-1", "c_race", "cl_race")
        assertEquals("操作系统", afterDiscover?.title)
        assertEquals("陈老师", afterDiscover?.teacher)
        assertEquals("https://p.chaoxing.com/c.jpg", afterDiscover?.coverUrl)
        assertEquals(1, afterDiscover?.totalTaskPoints)

        assertTrue(planCoordinator.syncCourses("acc-1") is AppResult.Success)
        val afterSecondSync = db.snapshotDao().getCourse("acc-1", "c_race", "cl_race")
        assertEquals(1, afterSecondSync?.totalTaskPoints)
        assertEquals(555555L, afterSecondSync?.platformModifiedAt)
    }

    @Test
    fun `ensureInitialPacingSynced retries after transient failure`() = runTest {
        var pacingAttempts = 0
        bridge.cxHandler = { method, _ ->
            when (method) {
                "engine.update_pacing" -> {
                    pacingAttempts++
                    if (pacingAttempts == 1) {
                        """{"schema_version":"v1","ok":false,""" +
                            """"error":{"code":"busy","class":"transient","message":"忙"}}"""
                    } else {
                        CX_MOCK_RESPONSES.getValue("engine.update_pacing")
                    }
                }

                "course.discover" -> CX_VIDEO_DISCOVER_OK
                else -> CX_EMPTY_OK
            }
        }

        val ref = CxCourseRef("c2", "cl2", "cp2")
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertEquals(1, pacingAttempts)
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertEquals(2, pacingAttempts)
        assertTrue(planCoordinator.discoverCourse("acc-1", ref) is AppResult.Success)
        assertEquals(2, pacingAttempts)
    }

    @Test
    fun `preferencesRepository migrates legacy defaults while preserving custom interval`() = runTest {
        db.preferenceDao().putAll(
            listOf(
                StudyPreferenceEntity("request_interval_ms", "400"),
                StudyPreferenceEntity(
                    "secretfont_download_url",
                    "https://raw.githubusercontent.com/onprs/ByebyeOCS-Chaoxing/" +
                        "a72835bb7ee2ec660add61f9143b7eb538876397/" +
                        "internal/secretfont/secretfont_reference.bin.gz",
                ),
            ),
        )
        val freshPrefs = StudyPreferencesRepository(db.preferenceDao())
        val migrated = freshPrefs.getCurrentSettings()
        assertEquals(StudyRuntimeSettings.DEFAULT_REQUEST_INTERVAL_MS, migrated.requestIntervalMs)
        assertEquals(StudyRuntimeSettings.DEFAULT_SECRETFONT_URL, migrated.secretFontDownloadUrl)

        freshPrefs.updateSettings(migrated.copy(requestIntervalMs = 800L))
        val customPrefs = StudyPreferencesRepository(db.preferenceDao())
        assertEquals(800L, customPrefs.getCurrentSettings().requestIntervalMs)
    }

    @Test
    fun `preferencesRepository preserves custom legacy v1 interval and url when schema version is absent`() = runTest {
        val customUrl = "https://mirror.example.com/secretfont_reference.bin.gz"
        db.preferenceDao().putAll(
            listOf(
                StudyPreferenceEntity("request_interval_ms", "750"),
                StudyPreferenceEntity("secretfont_download_url", customUrl),
            ),
        )
        val freshPrefs = StudyPreferencesRepository(db.preferenceDao())
        val migrated = freshPrefs.getCurrentSettings()
        assertEquals(750L, migrated.requestIntervalMs)
        assertEquals(customUrl, migrated.secretFontDownloadUrl)
        assertEquals("2", db.preferenceDao().getValue("settings_schema_version"))
    }

    private suspend fun awaitPlanSettled(planId: String) {
        withContext(Dispatchers.Default) {
            withTimeout(PLAN_WAIT_TIMEOUT_MS) {
                planCoordinator.observePlan(planId).first { it != null && it.status != StudyPlanStatus.RUNNING }
            }
        }
    }

    private fun installFullWorkflowMocks(onHintSeen: () -> Unit) {
        bridge.cxHandler = { method, paramsJson ->
            if (method == "course.discover" && paramsJson.contains("\"hint\"")) {
                onHintSeen()
            }
            CX_MOCK_RESPONSES[method] ?: CX_EMPTY_OK
        }
        bridge.tikuHandler = { rawReq ->
            val method = json.parseToJsonElement(rawReq).jsonObject["method"]?.jsonPrimitive?.content
            TIKU_MOCK_RESPONSES[method] ?: """{"api_version":"v1","ok":true,"data":{}}"""
        }
    }

    private fun defaultModelDraft(): TikuModelDraft = TikuModelDraft(
        displayName = "Solver",
        protocol = TikuRepository.PROTOCOL_OPENAI,
        baseUrl = "https://api.example.com/v1",
        upstreamModel = "gpt-4o",
        plainApiKey = "sk-key-12345678",
        slotRole = TikuSlotRole.DEFAULT,
    )

    private class FakeSessionProvider : ChaoxingAccountSessionProvider {
        var repairCount = 0
        override fun observeAccounts(): Flow<List<ChaoxingSharedAccount>> = flowOf(emptyList())

        override suspend fun getAccount(accountId: String): ChaoxingSharedAccount? = null

        override suspend fun exportSessionCookies(accountId: String): List<ChaoxingSessionCookie> = listOf(
            ChaoxingSessionCookie("UID", "12345", ".chaoxing.com", "/", true, true, 0.0),
        )

        override suspend fun repairSessionIfPossible(accountId: String): Boolean {
            repairCount++
            return true
        }
    }

    private class MutableProLicenseEngine : LicenseEngine {
        private val flow = MutableStateFlow<LicenseState>(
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
        override val state: StateFlow<LicenseState> = flow.asStateFlow()

        fun setLocked() {
            flow.value = LicenseState.Locked(reason = LockReason.REVOKED, deviceChallenge = "C")
        }

        override suspend fun getDeviceChallenge(): String = "C"

        override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
            Result.failure(UnsupportedOperationException())

        override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

        override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

        override suspend fun clearLicense() = Unit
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

    private companion object {
        const val FIXED_NOW_MS = 1_750_000_000_000L
        const val PLAN_WAIT_TIMEOUT_MS = 5_000L
        const val EVENT_END = 4
        const val EXPECTED_CHAPTER_CONCURRENCY = 12
        const val EXPECTED_INTERVAL_MS = 40L
        const val EXPECTED_REQUEST_BURST = 4
        const val CX_DISCOVER_WITH_CARD_INDEXES_AND_EMPTY_CHAPTER = """{
            "schema_version":"v1","ok":true,"data":{
                "course":{"course_id":"c_v2","class_id":"cl_v2","cpi":"cp_v2"},
                "title":"数据结构","teacher":"王老师","platform_modified_at":777777,
                "chapters":[
                    {"chapter_id":"ch_cards","number":"1.1","title":"链表","sort_order":1,
                     "card_indexes":[0,2],"attachments":[
                         {"card_index":0,"object_id":"v1","task_point_id":"job1","kind":"video","title":"视频","passed":false}
                     ]},
                    {"chapter_id":"ch_empty","number":"1.2","title":"导读","sort_order":2,
                     "card_indexes":[],"attachments":[]}
                ]
            }
        }"""
        const val CX_EMPTY_OK = """{"schema_version":"v1","ok":true,"data":{}}"""
        const val CX_EXPIRED_ERROR =
            """{"schema_version":"v1","ok":false,"error":""" +
                """{"code":"expired","class":"identity_invalid","message":"登录过期"}}"""
        const val CX_COURSE_LIST_OK =
            """{"schema_version":"v1","ok":true,"data":{"courses":""" +
                """[{"course_id":"c9","class_id":"cl9","cpi":"cp9","title":"计算机网络"}]}}"""
        const val CX_VIDEO_DISCOVER_OK = """{
            "schema_version":"v1","ok":true,"data":{
                "course":{"course_id":"c2","class_id":"cl2","cpi":"cp2"},
                "title":"线性代数","teacher":"李老师","platform_modified_at":888888,
                "chapters":[{
                    "chapter_id":"ch_v1","number":"1.1","title":"矩阵","sort_order":1,
                    "attachments":[{
                        "card_index":0,"object_id":"vid1","task_point_id":"job_vid",
                        "kind":"video","title":"视频1","duration_seconds":120,"played_seconds":0,"passed":false
                    }]
                }]
            }
        }"""
        const val CX_MEDIA_PREPARE_OK = """{
            "schema_version":"v1","ok":true,"data":{
                "duration_sec":120,"current_position_sec":0,"passed":false
            }
        }"""
        const val CX_MEDIA_STEP_DONE_OK = """{
            "schema_version":"v1","ok":true,"data":{
                "completed":true,"passed":true,"next_report_after_ms":0,
                "observation":{"position_seconds":120}
            }
        }"""
        const val CX_MEDIA_STEP_END_OK = """{
            "schema_version":"v1","ok":true,"data":{
                "completed":true,"passed":true,"next_report_after_ms":0,
                "observation":{"position_seconds":120}
            }
        }"""

        val CX_MOCK_RESPONSES = mapOf(
            "engine.update_pacing" to """{"schema_version":"v1","ok":true,"data":{"updated":true}}""",
            "course.discover" to """{
                "schema_version":"v1","ok":true,"data":{
                    "course":{"course_id":"c1","class_id":"cl1","cpi":"cp1"},
                    "title":"高等数学","teacher":"张老师","platform_modified_at":999999,
                    "chapters":[{
                        "chapter_id":"ch1","number":"1.1","title":"极限","sort_order":1,
                        "attachments":[
                            {"card_index":0,"object_id":"doc1","task_point_id":"job_doc",
                             "kind":"document","title":"课件1","passed":false},
                            {"card_index":1,"object_id":"quiz1","task_point_id":"job_quiz",
                             "kind":"quiz","title":"章节测验1","passed":false}
                        ]
                    }]
                }
            }""",
            "document.execute" to """{
                "schema_version":"v1","ok":true,"data":{
                    "completed":true,
                    "platform_completion":{"status":"confirmed","passed":true,"source":"document"}
                }
            }""",
            "work.read" to """{
                "schema_version":"v1","ok":true,"data":{
                    "sheet":{
                        "fingerprint":"fp-123","submitted":false,
                        "questions":[{"id":"q1","type":"single","title":"2+2=?",
                        "options":[{"label":"A","value":"A","text":"4"}]}]
                    }
                }
            }""",
            "work.map_answer" to """{"schema_version":"v1","ok":true,"data":{"question_id":"q1","values":["A"]}}""",
            "work.prepare_submit" to """{
                "schema_version":"v1","ok":true,"data":{
                    "endpoint":"https://mooc1.chaoxing.com/work/submit","fingerprint":"fp-123",
                    "already_submitted":false
                }
            }""",
            "work.commit_submit" to """{
                "schema_version":"v1","ok":false,"error":{
                    "code":"submit_timeout","class":"submission_unknown","message":"提交响应超时"
                }
            }""",
            "task.check" to """{
                "schema_version":"v1","ok":true,"data":{
                    "check":{"status":"confirmed","passed":true,"source":"card"}
                }
            }""",
        )

        val TIKU_MOCK_RESPONSES = mapOf(
            "question.cache_keys" to """{
                "api_version":"v1","ok":true,"data":{
                    "normalization_version":"v1","prompt_version":"v1","scope":"user",
                    "scope_key_hash":"h1","exact_cache_key":"k1","audio_transcription_keys":[],
                    "prepared":{"type":"single","title_text":"2+2=?","canonical_options":"A. 4"}
                }
            }""",
            "solver.solve" to """{
                "api_version":"v1","ok":true,"data":{
                    "request_id":"r1","status":"answered","answer":"A","cacheable":true,
                    "usage":{"total_tokens":42,"complete":true,"calls":[]}
                }
            }""",
        )
    }
}
