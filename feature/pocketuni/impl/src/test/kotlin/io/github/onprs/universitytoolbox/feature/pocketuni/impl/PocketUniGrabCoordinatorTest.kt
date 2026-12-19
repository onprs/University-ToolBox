package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.license.api.LockReason
import io.github.onprs.universitytoolbox.feature.pocketuni.api.POCKETUNI_TOOL_ID
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuGrabJobParamsDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniDatabase
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskStatus
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccessGuard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabMessageCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniLoginOutcome
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
class PocketUniGrabCoordinatorTest {
    private lateinit var database: PocketUniDatabase
    private lateinit var bridge: FakePocketUniNativeBridge
    private lateinit var licenseEngine: FakeLicenseEngine
    private lateinit var governance: FakeRemoteGovernanceRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var testScheduler: TestCoroutineScheduler
    private lateinit var accountRepository: PocketUniAccountRepository
    private lateinit var grabCoordinator: PocketUniGrabCoordinator
    private var ensureRunningCalls = 0
    private var stopIdleCalls = 0
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PocketUniDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        bridge = FakePocketUniNativeBridge()
        val dispatcher = UnconfinedTestDispatcher()
        testScheduler = dispatcher.scheduler
        appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = dispatcher
            override val default: CoroutineDispatcher = dispatcher
            override val main: CoroutineDispatcher = dispatcher
            override val mainImmediate: CoroutineDispatcher = dispatcher
        }
        val gateway = PocketUniNativeGateway(
            bridge = bridge,
            hostTransport = OkHttpHostTransport(OkHttpClient(), json),
            json = json,
            dispatchers = dispatchers,
        )
        val (engine, coordinator) = createTestLicenseCoordinator(LicenseTier.STANDARD, maxSubAccounts = 3)
        licenseEngine = engine
        governance = FakeRemoteGovernanceRepository()
        val accessGuard = PocketUniAccessGuard(coordinator, governance)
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
        val serviceController = object : PocketUniGrabForegroundServiceController {
            override fun ensureRunning() {
                ensureRunningCalls++
            }

            override fun stopIfIdle() {
                stopIdleCalls++
            }
        }
        // 预置一条冷启动遗留的 RUNNING 任务以验证启动对账会将其归位为 CANCELLED 且不影响新建任务
        database.grabTaskDao().let { dao ->
            runTest {
                dao.upsert(
                    PocketUniGrabTaskEntity(
                        id = "stale-task",
                        accountId = "stale-acc",
                        jobId = "stale-job",
                        title = "遗留任务",
                        paramsJson = "{}",
                        dryRun = false,
                        status = PocketUniGrabTaskStatus.RUNNING,
                        createdAtMs = 1L,
                        updatedAtMs = 1L,
                    ),
                )
            }
        }
        grabCoordinator = PocketUniGrabCoordinator(
            gateway = gateway,
            accountRepository = accountRepository,
            grabTaskDao = database.grabTaskDao(),
            grabEventDao = database.grabEventDao(),
            accessGuard = accessGuard,
            serviceController = serviceController,
            timeProvider = TimeProvider { 1_750_000_000_000L },
            dispatchers = dispatchers,
            appScope = appScope,
        )
    }

    @After
    fun tearDown() {
        appScope.cancel()
        database.close()
    }

    @Test
    fun `starting grab job persists events, updates stats, reconciles stale task, and stops service on completion`() =
        runTest {
            val stale = database.grabTaskDao().getById("stale-task")
            assertEquals(PocketUniGrabTaskStatus.CANCELLED, stale?.status)
            assertEquals(PocketUniGrabMessageCodec.STOPPED_APP_RESTARTED, stale?.lastMessage)

            configureDefaultLoginBridge()
            bridge.pollHandler = { jobId, _ ->
                """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":true,""" +
                    """"status":"completed","oldest_seq":1,"last_seq":2,"truncated":false,"events":[""" +
                    """{"seq":1,"job_id":"$jobId","method":"grab.run","type":"joined","terminal":false,""" +
                    """"payload":{"activityId":9901,"name":"志愿者招募","attempt":1,"message":"报名成功"}},""" +
                    """{"seq":2,"job_id":"$jobId","method":"grab.run","type":"completed","terminal":true,""" +
                    """"payload":{"summary":{"discovered":1,"scheduled":1,"joined":1,"failed":0,""" +
                    """"skipped":0,"attempts":1}}}]}}"""
            }

            val accountId = loginTestAccount()
            val started = grabCoordinator.startGrabTask(
                accountId = accountId,
                title = "志愿者招募",
                params = PuGrabJobParamsDto(ids = listOf(9901L)),
            )
            assertTrue(started is AppResult.Success)
            val taskId = (started as AppResult.Success).data.id

            val persisted = grabCoordinator.observeTasks(accountId)
                .first { tasks -> tasks.firstOrNull { it.id == taskId }?.status == PocketUniGrabTaskStatus.COMPLETED }
                .first { it.id == taskId }
            assertEquals(PocketUniGrabTaskStatus.COMPLETED, persisted.status)
            assertEquals(1, persisted.joined)
            assertEquals(1, persisted.attempts)
            assertEquals(1, persisted.discovered)

            val events = grabCoordinator.observeTaskEvents(taskId).first()
            assertEquals(2, events.size)
            assertTrue(ensureRunningCalls >= 1)
            assertTrue(stopIdleCalls >= 1)
        }

    @Test
    fun `access revocation and remote kill switch immediately stop running grab tasks`() = runTest {
        configureDefaultLoginBridge()
        // 保持长轮询返回进行中，模拟长时后台任务
        bridge.pollHandler = { jobId, afterSeq ->
            """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":false,""" +
                """"status":"running","oldest_seq":1,"last_seq":$afterSeq,"truncated":false,"events":[]}}"""
        }

        val accountId = loginTestAccount()
        val first = grabCoordinator.startGrabTask(accountId, "任务A", PuGrabJobParamsDto(ids = listOf(101L)))
        val firstId = (first as AppResult.Success).data.id

        // 触发远程熔断
        governance.setDisabledTools(mapOf(POCKETUNI_TOOL_ID to "maintenance"))

        val stoppedByGovernance = database.grabTaskDao().getById(firstId)
        assertEquals(PocketUniGrabTaskStatus.CANCELLED, stoppedByGovernance?.status)
        assertEquals(PocketUniGrabMessageCodec.STOPPED_ACCESS_REVOKED, stoppedByGovernance?.lastMessage)
        assertTrue(bridge.stoppedJobIds.contains("job-1"))
        assertEquals(0, grabCoordinator.serviceStatus.value.activeTaskCount)

        // 解除远程熔断后再测试授权吊销
        governance.setDisabledTools(emptyMap())
        bridge.startJobHandler = { _, _ ->
            """{"api_version":"v1","ok":true,"data":{"job_id":"job-2","method":"grab.run","started_at":"t"}}"""
        }
        val second = grabCoordinator.startGrabTask(accountId, "任务B", PuGrabJobParamsDto(ids = listOf(102L)))
        val secondId = (second as AppResult.Success).data.id

        licenseEngine.setState(LicenseState.Locked(LockReason.REVOKED, "CHALLENGE"))

        val stoppedByLicense = database.grabTaskDao().getById(secondId)
        assertEquals(PocketUniGrabTaskStatus.CANCELLED, stoppedByLicense?.status)
        assertTrue(bridge.stoppedJobIds.contains("job-2"))
    }

    @Test
    fun `push and pull deduplicate seq, keep out-of-order, preserve stop`() = runTest(testScheduler) {
        configureDefaultLoginBridge()
        val pollCount = AtomicInteger(0)
        bridge.pollHandler = { jobId, afterSeq ->
            if (pollCount.incrementAndGet() == 2) {
                // 第 2 轮拉取返回早于已推送 seq=2 的 seq=1、重复 seq=2 及瞬态失败 seq=3 (attempt=0)
                """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":false,""" +
                    """"status":"running","oldest_seq":1,"last_seq":3,"truncated":false,"events":[""" +
                    """{"seq":1,"job_id":"$jobId","method":"grab.run","type":"scheduled","terminal":false,""" +
                    """"payload":{"activityId":5001,"name":"讲座A"}},""" +
                    """{"seq":2,"job_id":"$jobId","method":"grab.run","type":"joined","terminal":false,""" +
                    """"payload":{"activityId":5001,"name":"讲座A","attempt":1,"message":"ok"}},""" +
                    """{"seq":3,"job_id":"$jobId","method":"grab.run","type":"failed","terminal":false,""" +
                    """"payload":{"activityId":5002,"name":"讲座B","attempt":0,"message":"transient"}}]}}"""
            } else {
                """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":false,""" +
                    """"status":"running","oldest_seq":1,"last_seq":$afterSeq,"truncated":false,"events":[]}}"""
            }
        }

        val accountId = loginTestAccount()
        val started = grabCoordinator.startGrabTask(accountId, "并发测试", PuGrabJobParamsDto(ids = listOf(5001L)))
        val taskId = (started as AppResult.Success).data.id
        val handle = bridge.lastCreatedHandle

        // 第 1 轮空拉取进入退避挂起后，先通过推送路径送达乱序 seq=2（将 lastSeq 推进至 2）
        bridge.emitEvent(
            handle,
            """{"seq":2,"job_id":"job-1","method":"grab.run","type":"joined","terminal":false,""" +
                """"payload":{"activityId":5001,"name":"讲座A","attempt":1,"message":"ok"}}""",
        )
        assertEquals(2L, database.grabTaskDao().getById(taskId)?.lastSeq)

        // 推进虚拟时间触发第 2 轮拉取（afterSeq 仍为 0），补齐乱序 seq=1 并幂等跳过重复 seq=2
        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()

        val taskAfterEvents = database.grabTaskDao().getById(taskId)!!
        assertEquals(1, taskAfterEvents.scheduled)
        assertEquals(1, taskAfterEvents.joined)
        assertEquals(1, taskAfterEvents.attempts)
        // 瞬态告警 attempt=0 不计入 failed
        assertEquals(0, taskAfterEvents.failed)
        val events = grabCoordinator.observeTaskEvents(taskId).first()
        assertEquals(3, events.size)

        // 手动停止后即使收到迟到的 job_failed 终态事件，也不得覆写 CANCELLED 状态与停止原因
        grabCoordinator.stopTask(taskId, reason = PocketUniGrabMessageCodec.STOPPED_MANUAL)
        bridge.emitEvent(
            handle,
            """{"seq":4,"job_id":"job-1","method":"grab.run","type":"job_failed","terminal":true,""" +
                """"error":{"code":"cancelled","message":"late fail"}}""",
        )
        val afterStop = database.grabTaskDao().getById(taskId)!!
        assertEquals(PocketUniGrabTaskStatus.CANCELLED, afterStop.status)
        assertEquals(PocketUniGrabMessageCodec.STOPPED_MANUAL, afterStop.lastMessage)
    }

    @Test
    fun `removing account stops running task monitor and releases foreground service`() = runTest {
        configureDefaultLoginBridge()
        bridge.pollHandler = { jobId, afterSeq ->
            """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":false,""" +
                """"status":"running","oldest_seq":1,"last_seq":$afterSeq,"truncated":false,"events":[]}}"""
        }

        val accountId = loginTestAccount()
        grabCoordinator.startGrabTask(accountId, "待删账号任务", PuGrabJobParamsDto(ids = listOf(777L)))
        assertEquals(1, grabCoordinator.serviceStatus.value.activeTaskCount)

        grabCoordinator.stopTasksForAccount(accountId)
        accountRepository.removeAccount(accountId)

        assertEquals(0, grabCoordinator.serviceStatus.value.activeTaskCount)
        assertTrue(bridge.stoppedJobIds.contains("job-1"))
    }

    private fun configureDefaultLoginBridge() {
        bridge.invokeHandler = { method, _ ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"tok-g","sid":1001,"deadline":1800000000,""" +
                        """"baseUserInfo":{"username":"g1","realname":"王五"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"g1","realname":"王五"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
    }

    private suspend fun loginTestAccount(): String {
        val login = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), "g1", "pwd")
        return (login as PocketUniLoginOutcome.Success).account.id
    }
}
