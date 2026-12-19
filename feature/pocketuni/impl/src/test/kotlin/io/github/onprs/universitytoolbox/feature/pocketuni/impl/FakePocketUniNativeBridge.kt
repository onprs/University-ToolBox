package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostEventSink
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostTransport
import io.github.onprs.universitytoolbox.core.byebyeocsnative.PocketUniNativeBridge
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 供第二课堂模块 JVM 单测使用的原生桥接内存替身，可精确拦截方法调用、取消调用并主动推送后台事件。
 */
internal class FakePocketUniNativeBridge : PocketUniNativeBridge {
    private val handleGen = AtomicLong(100L)
    private val helperJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    val invokeLog = CopyOnWriteArrayList<Pair<String, String>>()
    val cancelledCallIds = CopyOnWriteArrayList<String>()
    val stoppedJobIds = CopyOnWriteArrayList<String>()
    val closedHandles = CopyOnWriteArrayList<Long>()

    @Volatile
    var lastCreatedHandle: Long = 0L

    @Volatile
    var eventSink: NativeHostEventSink? = null

    @Volatile
    var invokeHandler: (method: String, payloadJson: String) -> String = { method, _ ->
        """{"api_version":"v1","ok":false,"error":{"code":"unknown_method","message":"unhandled $method"}}"""
    }

    @Volatile
    var startJobHandler: (method: String, paramsJson: String) -> String = { _, _ ->
        """{"api_version":"v1","ok":true,"data":{"job_id":"job-1","method":"grab.run",""" +
            """"started_at":"2026-12-19T00:00:00Z"}}"""
    }

    @Volatile
    var pollHandler: (jobId: String, afterSeq: Long) -> String = { jobId, afterSeq ->
        """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","method":"grab.run","done":true,""" +
            """"status":"completed","oldest_seq":1,"last_seq":$afterSeq,"truncated":false,"events":[]}}"""
    }

    override fun registerHostTransport(transport: NativeHostTransport?) = Unit

    override fun registerEventSink(sink: NativeHostEventSink?) {
        eventSink = sink
    }

    override fun createEngine(configJson: String): String {
        val id = handleGen.incrementAndGet()
        lastCreatedHandle = id
        return """{"api_version":"v1","ok":true,"data":{"handle":$id}}"""
    }

    override fun invoke(handle: Long, callId: String, method: String, payloadJson: String): String {
        invokeLog.add(method to payloadJson)
        if (method == "grab.poll") {
            val obj = runCatching { helperJson.decodeFromString<JsonObject>(payloadJson) }.getOrNull()
            val jobId = obj?.get("job_id")?.jsonPrimitive?.content.orEmpty()
            val afterSeq = obj?.get("after_seq")?.jsonPrimitive?.longOrNull ?: 0L
            return pollHandler(jobId, afterSeq)
        }
        return invokeHandler(method, payloadJson)
    }

    override fun cancel(handle: Long, callId: String): Boolean {
        cancelledCallIds.add(callId)
        return true
    }

    override fun startJob(handle: Long, method: String, paramsJson: String): String =
        startJobHandler(method, paramsJson)

    override fun pollEvents(handle: Long, jobId: String, afterSeq: Long, waitMs: Long): String =
        pollHandler(jobId, afterSeq)

    override fun stopJob(handle: Long, jobId: String): String {
        stoppedJobIds.add(jobId)
        return """{"api_version":"v1","ok":true,"data":{"job_id":"$jobId","stopped":true}}"""
    }

    override fun closeEngine(handle: Long): String {
        closedHandles.add(handle)
        return """{"api_version":"v1","ok":true,"data":{"closed":true}}"""
    }

    fun emitEvent(handle: Long, eventJson: String) {
        eventSink?.onEvent(handle, eventJson.toByteArray(Charsets.UTF_8))
    }
}

internal class FakeLicenseEngine(initialTier: LicenseTier = LicenseTier.STANDARD, maxSubAccounts: Int = 3) :
    LicenseEngine {
    private val defaultEntitlement = LicenseEntitlement(
        serialId = "TEST-PU",
        tier = initialTier,
        grantedScopes = setOf(LicenseEntitlement.WILDCARD_SCOPE),
        maxSubAccounts = maxSubAccounts,
        expiresAtEpochSec = null,
        isOfficialEngine = false,
    )
    private val flow = MutableStateFlow<LicenseState>(LicenseState.Unlocked(defaultEntitlement))
    override val state: StateFlow<LicenseState> = flow.asStateFlow()

    fun setState(next: LicenseState) {
        flow.value = next
    }

    override suspend fun getDeviceChallenge(): String = "CHALLENGE"

    override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> = Result.success(defaultEntitlement)

    override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

    override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

    override suspend fun clearLicense() {
        flow.value = LicenseState.Locked(LockReason.NOT_ACTIVATED, "CHALLENGE")
    }
}

internal fun createTestLicenseCoordinator(
    tier: LicenseTier = LicenseTier.STANDARD,
    maxSubAccounts: Int = 3,
): Pair<FakeLicenseEngine, LicenseCoordinator> {
    val engine = FakeLicenseEngine(initialTier = tier, maxSubAccounts = maxSubAccounts)
    return engine to LicenseCoordinator(engine, TimeProvider { 1_750_000_000L })
}

internal class FakeRemoteGovernanceRepository : RemoteGovernanceRepository {
    private val mutableDisabled = MutableStateFlow<Map<String, String?>>(emptyMap())
    override val disabledTools: StateFlow<Map<String, String?>> = mutableDisabled.asStateFlow()
    private val mutableManifest = MutableStateFlow<UpdateManifest?>(null)
    override val latestManifest: StateFlow<UpdateManifest?> = mutableManifest.asStateFlow()

    fun setDisabledTools(disabled: Map<String, String?>) {
        mutableDisabled.value = disabled
    }

    override fun isToolDisabled(toolId: String): Boolean = toolId in mutableDisabled.value

    override fun disableReason(toolId: String): String? = mutableDisabled.value[toolId]

    override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
        AppResult.Failure(DomainError.Unsupported("not used in unit test"))

    override suspend fun applyManifest(manifest: UpdateManifest) {
        mutableDisabled.value = manifest.disabledTools
        mutableManifest.value = manifest
    }
}
