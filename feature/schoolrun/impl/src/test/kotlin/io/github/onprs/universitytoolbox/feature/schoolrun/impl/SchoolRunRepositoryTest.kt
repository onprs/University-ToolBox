package io.github.onprs.universitytoolbox.feature.schoolrun.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunDatabase
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunEndpointConfig
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordDeleteFilter
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordDeleteScope
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.RecordSortOrder
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccountRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunLedgerRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationDirection
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationUploadPlan
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SchoolRunRepositoryTest {
    private lateinit var database: SchoolRunDatabase
    private lateinit var apiClient: FakeSchoolRunApiClient
    private lateinit var accountRepository: SchoolRunAccountRepository
    private lateinit var repository: SchoolRunRepository
    private var fixedNowMs = 1_760_000_000_000L // 2025-10-09T08:53:20Z

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SchoolRunDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        apiClient = FakeSchoolRunApiClient()
        val (accessGuard, _) = createTestAccessGuard()
        val clock = TimeProvider { fixedNowMs }
        accountRepository = SchoolRunAccountRepository(
            accountDao = database.accountDao(),
            apiClient = apiClient,
            secretCipher = FakeSchoolRunSecretCipher(),
            accessGuard = accessGuard,
            timeProvider = clock,
        )
        val ledgerRepository = SchoolRunLedgerRepository(
            accountRepository = accountRepository,
            apiClient = apiClient,
            ledgerDao = database.ledgerDao(),
            timeProvider = clock,
            json = json,
        )
        repository = SchoolRunRepository(
            accountRepository = accountRepository,
            ledgerRepository = ledgerRepository,
            apiClient = apiClient,
            timeProvider = clock,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `v1 login falls back to pe-only when whf fails and refreshes expired token automatically`() = runTest {
        apiClient.failWhfLogin = true
        val loginRes = accountRepository.loginAndSave(
            endpoint = SchoolRunEndpointConfig.fromPreset(SchoolRunBackendPreset.V1),
            studentNo = "20250001",
            password = "secret",
        )
        assertTrue(loginRes is AppResult.Success)
        val account = (loginRes as AppResult.Success).data
        assertTrue(account.peOnly)
        assertEquals("20250001@sdkjdx@v1", account.id)

        apiClient.failNextStatsOnceWith401 = true
        val dashRes = repository.fetchDashboard(account.id)
        assertTrue("遇到 401 后应自动刷新令牌并成功重试", dashRes is AppResult.Success)
    }

    @Test
    fun `ledger batches are strictly isolated per account and rollback refuses foreign records`() = runTest {
        val accA = (
            accountRepository.loginAndSave(
                endpoint = SchoolRunEndpointConfig.fromPreset(SchoolRunBackendPreset.V1),
                studentNo = "1001",
                password = "pwd",
            ) as AppResult.Success
            ).data
        val accB = (
            accountRepository.loginAndSave(
                endpoint = SchoolRunEndpointConfig.fromPreset(SchoolRunBackendPreset.V2),
                studentNo = "1002",
                password = "pwd",
            ) as AppResult.Success
            ).data

        apiClient.currentStudentForUploads = "1001"
        val dashA = (repository.fetchDashboard(accA.id) as AppResult.Success).data
        val uploadRes = (
            repository.executeUploadPlan(
                accountId = accA.id,
                plan = SimulationUploadPlan(
                    days = 2,
                    direction = SimulationDirection.FUTURE,
                    seed = 11L,
                ),
                rules = dashA.rules,
                assignedCheckpoints = dashA.assignedCheckpoints,
                zoneId = ZoneOffset.UTC,
            ) as AppResult.Success
            ).data

        assertEquals(2, uploadRes.validIds.size)
        assertEquals(1, repository.observeLedgerBatches(accA.id).first().size)
        assertTrue("B 账号账本必须为空，不得读取 A 的账本", repository.observeLedgerBatches(accB.id).first().isEmpty())

        // 将第二条记录篡改为他人学号，验证回滚前归属校验拒绝删除他人记录
        val foreignId = uploadRes.validIds[1]
        apiClient.recordsById[foreignId] = apiClient.recordsById[foreignId]!!.copy(studentId = "9999")

        val rollbackRes = (repository.rollbackBatches(accA.id, batchId = uploadRes.batchId) as AppResult.Success).data
        assertEquals(1, rollbackRes.deletedCount)
        assertEquals(1, rollbackRes.skippedForeignCount)
        assertFalse("属于他人的记录不得发出 DELETE", foreignId in apiClient.deletedRecordIds)
        assertNotNull("属于他人的记录仍保留在服务端", apiClient.recordsById[foreignId])
    }

    @Test
    fun `audit prune adopt forget and conditional pickRecords work end to end`() = runTest {
        val acc = (
            accountRepository.loginAndSave(
                endpoint = SchoolRunEndpointConfig.fromPreset(SchoolRunBackendPreset.V2),
                studentNo = "20250001",
                password = "pwd",
            ) as AppResult.Success
            ).data
        val dash = (repository.fetchDashboard(acc.id) as AppResult.Success).data

        // 预置 2 条过去记录 + 3 条未来同指纹记录
        val dayMs = 86_400_000L
        apiClient.recordsById["past-1"] = SunshineRunRecordDto(
            id = "past-1",
            studentId = "20250001",
            startTime = fixedNowMs - 2 * dayMs,
            totalDistance = 2050.0,
            avgPace = 5.5,
            totalDuration = 676_500L,
            valid = true,
        )
        apiClient.recordsById["past-2"] = SunshineRunRecordDto(
            id = "past-2",
            studentId = "20250001",
            startTime = fixedNowMs - dayMs,
            totalDistance = 2100.0,
            avgPace = 5.4,
            totalDuration = 680_400L,
            valid = true,
        )
        repeat(3) { idx ->
            apiClient.recordsById["fp-$idx"] = SunshineRunRecordDto(
                id = "fp-$idx",
                studentId = "20250001",
                startTime = fixedNowMs + (idx + 1) * dayMs,
                totalDistance = 2060.0,
                avgPace = 5.6,
                totalDuration = 692_000L,
                valid = true,
            )
        }

        // 条件筛选过去记录按最新取 1 条
        val picked = repository.pickRecordsForDeletion(
            records = apiClient.recordsById.values.toList(),
            filter = RecordDeleteFilter(
                scope = RecordDeleteScope.PAST,
                count = 1,
                order = RecordSortOrder.NEWEST,
            ),
            zoneId = ZoneOffset.UTC,
        )
        assertEquals(listOf("past-2"), picked.map { it.id })

        // 从服务端指纹反推最大组（3 条 fp-*）并登记
        val adopt = (repository.adoptFromServer(acc.id, applyToLedger = true) as AppResult.Success).data
        assertEquals(3, adopt.group?.records?.size)
        assertNotNull(adopt.registeredBatchId)

        // 手动在服务端删掉其中一条，验证对账发现 orphan 并通过 prune 清理
        apiClient.recordsById.remove("fp-0")
        val audit = (repository.auditLedger(acc.id, ZoneOffset.UTC) as AppResult.Success).data
        assertEquals(listOf("fp-0"), audit.orphanIds)
        assertEquals(2, audit.unregisteredServerIds.size)

        val pruned = (repository.pruneLedger(acc.id, ZoneOffset.UTC) as AppResult.Success).data
        assertEquals(1, pruned.removedEntriesCount)
        assertTrue(pruned.auditAfter.orphanIds.isEmpty())

        // 清空本地账本不影响服务端记录
        val serverCountBeforeForget = apiClient.recordsById.size
        repository.forgetLedger(acc.id)
        assertTrue(repository.observeLedgerBatches(acc.id).first().isEmpty())
        assertEquals(serverCountBeforeForget, apiClient.recordsById.size)
        assertTrue(dash.assignedCheckpoints.checkpoints.isNotEmpty())
    }
}
