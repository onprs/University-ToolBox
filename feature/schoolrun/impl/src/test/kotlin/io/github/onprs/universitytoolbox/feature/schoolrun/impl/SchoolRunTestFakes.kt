package io.github.onprs.universitytoolbox.feature.schoolrun.impl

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
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunSecretCipher
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.AssignedCheckpointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.CampusLoginResult
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.CheckpointAssignResponseDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolOptionDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunSettingsDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunStatsDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.UploadRunResponse
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.UploadSunshineRunPayloadDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.WhfLoginResult
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccessGuard
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class FakeSchoolRunSecretCipher : SchoolRunSecretCipher {
    override fun encryptPassword(accountId: String, plainPassword: String): String = "enc-pwd:$accountId:$plainPassword"

    override fun decryptPassword(accountId: String, ciphertext: String): String =
        ciphertext.removePrefix("enc-pwd:$accountId:")

    override fun encryptToken(accountId: String, tokenKind: String, plainToken: String): String =
        "enc-tok:$accountId:$tokenKind:$plainToken"

    override fun decryptToken(accountId: String, tokenKind: String, ciphertext: String): String =
        ciphertext.removePrefix("enc-tok:$accountId:$tokenKind:")
}

internal class FakeSchoolRunLicenseEngine(initialTier: LicenseTier = LicenseTier.STANDARD, maxSubAccounts: Int = 5) :
    LicenseEngine {
    private val mutableState = MutableStateFlow<LicenseState>(
        LicenseState.Unlocked(
            LicenseEntitlement(
                serialId = "TEST-SR",
                tier = initialTier,
                grantedScopes = setOf(LicenseEntitlement.WILDCARD_SCOPE),
                maxSubAccounts = maxSubAccounts,
                expiresAtEpochSec = null,
                isOfficialEngine = false,
            ),
        ),
    )
    override val state: StateFlow<LicenseState> = mutableState.asStateFlow()

    fun setTier(tier: LicenseTier, maxSubAccounts: Int = 5) {
        mutableState.value = LicenseState.Unlocked(
            LicenseEntitlement(
                serialId = "TEST-SR-${tier.name}",
                tier = tier,
                grantedScopes = setOf(LicenseEntitlement.WILDCARD_SCOPE),
                maxSubAccounts = maxSubAccounts,
                expiresAtEpochSec = null,
                isOfficialEngine = false,
            ),
        )
    }

    override suspend fun getDeviceChallenge(): String = "CHALLENGE"

    override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
        Result.failure(UnsupportedOperationException())

    override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

    override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

    override suspend fun clearLicense() = Unit
}

internal class FakeRemoteGovernanceRepository : RemoteGovernanceRepository {
    private val disabled = MutableStateFlow<Map<String, String?>>(emptyMap())
    private val manifest = MutableStateFlow<UpdateManifest?>(null)

    override val disabledTools: StateFlow<Map<String, String?>> = disabled.asStateFlow()
    override val latestManifest: StateFlow<UpdateManifest?> = manifest.asStateFlow()

    override fun isToolDisabled(toolId: String): Boolean = toolId in disabled.value

    override fun disableReason(toolId: String): String? = disabled.value[toolId]

    override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
        AppResult.Failure(DomainError.Unknown("unused"))

    override suspend fun applyManifest(manifest: UpdateManifest) {
        this.manifest.value = manifest
        disabled.value = manifest.disabledTools
    }
}

internal fun createTestAccessGuard(
    tier: LicenseTier = LicenseTier.STANDARD,
    maxSubAccounts: Int = 5,
): Pair<SchoolRunAccessGuard, FakeSchoolRunLicenseEngine> {
    val engine = FakeSchoolRunLicenseEngine(initialTier = tier, maxSubAccounts = maxSubAccounts)
    val coordinator = LicenseCoordinator(engine, TimeProvider { 1_760_000_000L })
    val governance = FakeRemoteGovernanceRepository()
    return SchoolRunAccessGuard(coordinator, governance) to engine
}

internal class FakeSchoolRunApiClient : SchoolRunApiClient {
    var schools: List<SchoolOptionDto> = listOf(
        SchoolOptionDto(id = 2L, schoolId = "sdkjdx", schoolName = "山东科技大学"),
        SchoolOptionDto(id = 3L, schoolId = "other", schoolName = "示例大学"),
    )
    var failWhfLogin: Boolean = false
    var failNextStatsOnceWith401: Boolean = false
    var settings: SchoolRunSettingsDto = SchoolRunSettingsDto(
        gender = "0",
        paceMinMale = 3.0,
        paceMaxMale = 9.0,
        totalDistanceMale = 2000.0,
        timeStart = "06:00",
        timeEnd = "00:30",
        runsPerWeek = 7,
        semesterRunsRequired = 30,
        checkpointCount = 3,
    )
    var assigned: CheckpointAssignResponseDto = CheckpointAssignResponseDto(
        checkpoints = listOf(
            AssignedCheckpointDto(1L, "北门", 36.0000, 120.1200, 1),
            AssignedCheckpointDto(2L, "操场", 36.0010, 120.1200, 2),
            AssignedCheckpointDto(3L, "图书馆", 36.0010, 120.1214, 3),
        ),
        totalCheckPoints = 3,
        requiredDistanceMeters = 2000.0,
        groupKey = "g1",
        groupName = "默认路线",
    )
    val recordsById = LinkedHashMap<String, SunshineRunRecordDto>()
    val deletedRecordIds = mutableListOf<String>()
    var currentStudentForUploads: String = "20250001"
    private val seq = AtomicInteger(1)
    private val loginSeq = AtomicInteger(1)

    override suspend fun fetchSchoolOptions(peBaseUrl: String): AppResult<List<SchoolOptionDto>> =
        AppResult.Success(schools)

    override suspend fun whfLogin(
        whfBaseUrl: String,
        schoolCode: String,
        studentNo: String,
        password: String,
    ): AppResult<WhfLoginResult> {
        if (failWhfLogin || password == "wrong") {
            return AppResult.Failure(DomainError.Unauthorized("whf 密码错误"))
        }
        return AppResult.Success(WhfLoginResult(token = "whf-tok-$studentNo", name = "测试同学", userId = "100"))
    }

    override suspend fun campusLogin(
        peBaseUrl: String,
        schoolNumericId: Long,
        studentNo: String,
        password: String,
    ): AppResult<CampusLoginResult> {
        if (password == "wrong") {
            return AppResult.Failure(DomainError.Unauthorized("账号或密码错误"))
        }
        currentStudentForUploads = studentNo
        return AppResult.Success(
            CampusLoginResult(
                token = "campus-tok-$studentNo-${loginSeq.getAndIncrement()}",
                tokenSubject = studentNo,
            ),
        )
    }

    override suspend fun getMySettings(peBaseUrl: String, campusToken: String): AppResult<SchoolRunSettingsDto> =
        AppResult.Success(settings)

    override suspend fun getMyCampusZone(peBaseUrl: String, campusToken: String): AppResult<List<LatLngPointDto>> =
        AppResult.Success(emptyList())

    override suspend fun getMyStats(peBaseUrl: String, campusToken: String): AppResult<SchoolRunStatsDto> {
        if (failNextStatsOnceWith401) {
            failNextStatsOnceWith401 = false
            return AppResult.Failure(DomainError.Unauthorized("token expired"))
        }
        val list = recordsById.values
        return AppResult.Success(
            SchoolRunStatsDto(
                totalRuns = list.size,
                validRuns = list.count { it.valid },
                semesterRunsRequired = settings.semesterRunsRequired ?: 30,
                totalDistance = list.sumOf { it.totalDistance },
                totalDuration = list.sumOf { it.totalDuration },
                totalCalories = list.sumOf { it.calories },
            ),
        )
    }

    override suspend fun assignCheckpoints(
        peBaseUrl: String,
        campusToken: String,
        excludeGroupTags: List<String>,
        latitude: Double?,
        longitude: Double?,
    ): AppResult<CheckpointAssignResponseDto> = AppResult.Success(assigned)

    override suspend fun uploadRun(
        peBaseUrl: String,
        campusToken: String,
        payload: UploadSunshineRunPayloadDto,
    ): AppResult<UploadRunResponse> {
        val id = "srv-rec-${seq.getAndIncrement()}"
        val rec = SunshineRunRecordDto(
            id = id,
            userName = "测试同学",
            studentId = currentStudentForUploads,
            startTime = payload.startTime,
            endTime = payload.endTime,
            totalDistance = payload.totalDistance,
            totalDuration = payload.totalDuration,
            avgPace = payload.avgPace,
            calories = payload.calories,
            checkPointsCount = payload.checkPointsCount,
            totalCheckPoints = payload.totalCheckPoints,
            createdAt = payload.endTime + 1000L,
            valid = payload.valid,
            invalidReason = payload.invalidReason,
        )
        recordsById[id] = rec
        return AppResult.Success(UploadRunResponse(success = true, message = "上传成功", record = rec))
    }

    override suspend fun getMyRecords(
        peBaseUrl: String,
        campusToken: String,
        page: Int,
        size: Int,
    ): AppResult<List<SunshineRunRecordDto>> = AppResult.Success(recordsById.values.toList())

    override suspend fun getRecord(
        peBaseUrl: String,
        campusToken: String,
        recordId: String,
    ): AppResult<SunshineRunRecordDto?> = AppResult.Success(recordsById[recordId])

    override suspend fun deleteRecord(peBaseUrl: String, campusToken: String, recordId: String): AppResult<Boolean> {
        deletedRecordIds.add(recordId)
        val existed = recordsById.remove(recordId) != null
        return AppResult.Success(existed)
    }
}
