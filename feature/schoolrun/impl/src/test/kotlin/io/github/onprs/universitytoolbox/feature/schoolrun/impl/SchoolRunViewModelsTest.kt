package io.github.onprs.universitytoolbox.feature.schoolrun.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SchoolRunNavKey
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunDatabase
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccountRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunLedgerRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRepository
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SimulationDirection
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunAccountsViewModel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeTab
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunHomeViewModel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunRecordDetailViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SchoolRunViewModelsTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var database: SchoolRunDatabase
    private lateinit var apiClient: FakeSchoolRunApiClient
    private lateinit var accountRepository: SchoolRunAccountRepository
    private lateinit var repository: SchoolRunRepository
    private val clock = TimeProvider { 1_760_000_000_000L }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SchoolRunDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        apiClient = FakeSchoolRunApiClient()
        val (guard, _) = createTestAccessGuard(LicenseTier.STANDARD)
        accountRepository = SchoolRunAccountRepository(
            accountDao = database.accountDao(),
            apiClient = apiClient,
            secretCipher = FakeSchoolRunSecretCipher(),
            accessGuard = guard,
            timeProvider = clock,
        )
        val ledgerRepository = SchoolRunLedgerRepository(
            accountRepository = accountRepository,
            apiClient = apiClient,
            ledgerDao = database.ledgerDao(),
            timeProvider = clock,
            json = Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            },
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
        Dispatchers.resetMain()
    }

    @Test
    fun `accounts home and detail viewmodels coordinate login upload records and deletion`() = runTest(testDispatcher) {
        val (guard, engine) = createTestAccessGuard(LicenseTier.STANDARD)
        val accountsVm = SchoolRunAccountsViewModel(accountRepository)
        advanceUntilIdle()
        assertEquals(2, accountsVm.uiState.value.availableSchools.size)

        accountsVm.selectBackendPreset(SchoolRunBackendPreset.V2)
        accountsVm.updateCredentials(studentNo = "20250001", password = "pwd")
        accountsVm.login()
        advanceUntilIdle()
        assertEquals(1, accountsVm.uiState.value.accounts.size)

        val homeVm = SchoolRunHomeViewModel(guard, accountRepository, repository, clock)
        advanceUntilIdle()
        assertNotNull(homeVm.uiState.value.dashboard)
        assertNotNull(homeVm.uiState.value.previewTrack)

        homeVm.updateSimulationForm { it.copy(direction = SimulationDirection.TODAY, seedInput = "9") }
        homeVm.startSimulationUpload()
        advanceUntilIdle()
        val report = homeVm.uiState.value.lastUploadReport
        assertNotNull(report)
        assertEquals(1, report?.validIds?.size)

        homeVm.selectTab(SchoolRunHomeTab.RECORDS)
        advanceUntilIdle()
        assertEquals(1, homeVm.uiState.value.serverRecords.size)

        val accountId = homeVm.uiState.value.selectedAccount!!.id
        val recordId = report!!.validIds.first()
        val detailVm = SchoolRunRecordDetailViewModel(
            navKey = SchoolRunNavKey.RecordDetail(accountId, recordId),
            repository = repository,
        )
        advanceUntilIdle()
        assertEquals(recordId, detailVm.uiState.value.record?.id)

        detailVm.deleteRecord()
        advanceUntilIdle()
        assertTrue(detailVm.uiState.value.deletedSuccessfully)

        // 降级授权后 HomeViewModel 应立刻反映受限态
        engine.setTier(LicenseTier.FREE)
        advanceUntilIdle()
        assertFalse(homeVm.uiState.value.isAllowed)
    }
}
