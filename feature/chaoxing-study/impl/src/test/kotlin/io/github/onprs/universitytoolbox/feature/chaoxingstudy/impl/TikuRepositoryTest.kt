package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.HostWireRequest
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
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuQuestionInput
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyAccessGuard
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuModelDraft
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuSolveAuditor
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TikuRepositoryTest {

    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var transport: OkHttpHostTransport
    private lateinit var licenseEngine: MutableLicenseEngine
    private lateinit var repository: TikuRepository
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
        transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(
            bridge = bridge,
            hostTransport = transport,
            hostCache = NoopHostCache,
            json = json,
            dispatchers = ImmediateDispatchers,
        )
        licenseEngine = MutableLicenseEngine()
        val accessGuard = StudyAccessGuard(
            licenseCoordinator = LicenseCoordinator(
                licenseEngine = licenseEngine,
                timeProvider = TimeProvider { FIXED_NOW_MS },
            ),
            remoteGovernanceRepository = AlwaysEnabledGovernance,
        )
        repository = TikuRepository(
            modelDao = db.tikuModelDao(),
            cacheDao = db.tikuCacheDao(),
            solveAuditor = TikuSolveAuditor(db.tikuCacheDao(), db.tikuAuditDao(), json),
            secretCipher = FakeSecretCipher,
            nativeGateway = gateway,
            hostTransport = transport,
            accessGuard = accessGuard,
            json = json,
            timeProvider = TimeProvider { FIXED_NOW_MS },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `saveModel rejects insecure public LAN and IPv6 cleartext loopback while allowing safe endpoints`() = runTest {
        val badPublic = repository.saveModel(
            TikuModelDraft(
                displayName = "Bad Public",
                protocol = TikuRepository.PROTOCOL_OPENAI,
                baseUrl = "http://api.example.com/v1",
                upstreamModel = "gpt-4o",
                plainApiKey = "sk-test-12345678",
            ),
        )
        assertTrue(badPublic is AppResult.Failure)

        val badLanHttp = repository.saveModel(
            TikuModelDraft(
                displayName = "Bad LAN HTTP",
                protocol = TikuRepository.PROTOCOL_OLLAMA,
                baseUrl = "http://192.168.1.20:11434",
                upstreamModel = "qwen2.5",
                allowPrivateLan = true,
            ),
        )
        assertTrue(badLanHttp is AppResult.Failure)

        val badIpv6Cleartext = repository.saveModel(
            TikuModelDraft(
                displayName = "Bad IPv6 HTTP",
                protocol = TikuRepository.PROTOCOL_OLLAMA,
                baseUrl = "http://[::1]:11434",
                upstreamModel = "qwen2.5",
                allowLoopback = true,
            ),
        )
        assertTrue(badIpv6Cleartext is AppResult.Failure)

        val badUnspecified = repository.saveModel(
            TikuModelDraft(
                displayName = "Bad 0.0.0.0",
                protocol = TikuRepository.PROTOCOL_OLLAMA,
                baseUrl = "http://0.0.0.0:11434",
                upstreamModel = "qwen2.5",
                allowLoopback = true,
            ),
        )
        assertTrue(badUnspecified is AppResult.Failure)

        val goodLocal = repository.saveModel(
            TikuModelDraft(
                displayName = "Local Ollama",
                protocol = TikuRepository.PROTOCOL_OLLAMA,
                baseUrl = "http://127.0.0.1:11434",
                upstreamModel = "qwen2.5",
                allowLoopback = true,
            ),
        )
        assertTrue(goodLocal is AppResult.Success)
        val saved = (goodLocal as AppResult.Success).data
        assertEquals(TikuSlotRole.DEFAULT, saved.slotRole)
    }

    @Test
    fun `discoverModels decrypts stored key when blank and cleans up temporary allowlist in finally`() = runTest {
        val saved = (
            repository.saveModel(
                TikuModelDraft(
                    displayName = "Primary",
                    protocol = TikuRepository.PROTOCOL_OPENAI,
                    baseUrl = "https://api.example.com/v1",
                    upstreamModel = "gpt-4o",
                    plainApiKey = "sk-stored-secret",
                ),
            ) as AppResult.Success
            ).data

        var seenApiKey = ""
        bridge.tikuHandler = { rawReq ->
            val payload = json.parseToJsonElement(rawReq).jsonObject["payload"]?.jsonObject
            seenApiKey = payload?.get("api_key")?.jsonPrimitive?.content.orEmpty()
            """{"api_version":"v1","ok":true,"data":{"models":""" +
                """[{"id":"gpt-4.1","capabilities":["vision","tool_call"],"context":128000}]}}"""
        }

        val discoverRes = repository.discoverModels(
            protocol = TikuRepository.PROTOCOL_OPENAI,
            baseUrl = "http://127.0.0.1:11434/v1",
            apiKey = "",
            vendor = "openai",
            allowLoopback = true,
            allowPrivateLan = false,
            existingModelId = saved.modelId,
        )
        assertTrue(discoverRes is AppResult.Success)
        assertEquals("sk-stored-secret", seenApiKey)

        // 临时本机放行在 discoverModels 结束后必须回收，再次通过宿主通道访问应被拒绝
        val tempReq = json.encodeToString(
            HostWireRequest(method = "GET", url = "http://127.0.0.1:11434/v1/models"),
        ).toByteArray()
        val blocked = runCatching {
            transport.execute(OkHttpHostTransport.CHANNEL_TIKU, "hop-check", tempReq)
        }.exceptionOrNull()
        assertTrue(blocked is IOException)
    }

    @Test
    fun `locked license blocks repository operations`() = runTest {
        licenseEngine.setLocked()
        val saveRes = repository.saveModel(
            TikuModelDraft(
                displayName = "Blocked",
                protocol = TikuRepository.PROTOCOL_OPENAI,
                baseUrl = "https://api.example.com/v1",
                upstreamModel = "gpt-4o",
                plainApiKey = "sk-test",
            ),
        )
        assertTrue(saveRes is AppResult.Failure && saveRes.error is DomainError.Unauthorized)

        val checkRes = repository.checkReachability(
            protocol = TikuRepository.PROTOCOL_OPENAI,
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-test",
            allowLoopback = false,
            allowPrivateLan = false,
        )
        assertTrue(checkRes is AppResult.Failure && checkRes.error is DomainError.Unauthorized)
    }

    @Test
    fun `public HTTPS model with allowLoopback enabled still rejects DNS resolution to loopback`() = runTest {
        val saved = repository.saveModel(
            TikuModelDraft(
                displayName = "Public With Loopback Flag",
                protocol = TikuRepository.PROTOCOL_OPENAI,
                baseUrl = "https://evil-rebind.example.com/v1",
                upstreamModel = "gpt-4o",
                plainApiKey = "sk-test-1234",
                allowLoopback = true,
            ),
        )
        assertTrue(saved is AppResult.Success)
        val policy = transport.currentTikuEndpointPolicy()
        assertFalse(
            policy.isResolvedAddressAllowed(
                "https://evil-rebind.example.com/v1/models".toHttpUrl(),
                InetAddress.getByName("127.0.0.1"),
            ),
        )
    }

    @Test
    fun `solveQuestion serves exact cache hit at zero token and records partial calls on failure`() = runTest {
        val saveRes = repository.saveModel(
            TikuModelDraft(
                displayName = "Primary",
                protocol = TikuRepository.PROTOCOL_OPENAI,
                baseUrl = "https://api.example.com/v1",
                upstreamModel = "gpt-4o-mini",
                plainApiKey = "sk-secret-987654321",
                slotRole = TikuSlotRole.DEFAULT,
            ),
        )
        assertTrue(saveRes is AppResult.Success)

        var solveCount = 0
        bridge.tikuHandler = { rawReq ->
            val reqObj = json.parseToJsonElement(rawReq).jsonObject
            when (reqObj["method"]?.jsonPrimitive?.content) {
                "question.cache_keys" -> CACHE_KEYS_OK
                "solver.solve" -> {
                    solveCount++
                    if (solveCount == 1) SOLVE_SUCCESS_OK else SOLVE_RATE_LIMITED_ERR
                }

                else -> """{"api_version":"v1","ok":false,"error":{"code":"unknown","message":"unknown"}}"""
            }
        }

        val q = TikuQuestionInput(title = "1+1=?", options = "A. 2", type = "single")
        val first = repository.solveQuestion(q, cacheScopeKey = "acc-00001")
        assertTrue(first is AppResult.Success)
        val firstData = (first as AppResult.Success).data
        assertFalse(firstData.fromCache)
        assertEquals(FIRST_QUERY_TOKENS, firstData.totalTokens)

        val second = repository.solveQuestion(q, cacheScopeKey = "acc-00001")
        assertTrue(second is AppResult.Success)
        val secondData = (second as AppResult.Success).data
        assertTrue(secondData.fromCache)
        assertEquals(0L, secondData.totalTokens)
        assertEquals(1, solveCount)

        val third = repository.solveQuestion(q, cacheScopeKey = "acc-00001", forceRefresh = true)
        assertTrue(third is AppResult.Failure)

        val summary = repository.observeUsageSummary().first()
        assertEquals(3, summary.totalQueries)
        assertEquals(1, summary.cacheHits)
        assertEquals(TOTAL_EXPECTED_TOKENS, summary.totalTokens)
    }

    @Test
    fun `syncTransportEndpointPolicy produces value-equal policies when unchanged and distinct when changed`() =
        runTest {
            assertTrue(
                repository.saveModel(
                    TikuModelDraft(
                        displayName = "LocalOllama",
                        protocol = TikuRepository.PROTOCOL_OLLAMA,
                        baseUrl = "http://127.0.0.1:11434/api",
                        upstreamModel = "qwen2.5",
                        allowLoopback = true,
                    ),
                ) is AppResult.Success,
            )

            repository.syncTransportEndpointPolicy()
            val firstPolicy = transport.currentTikuEndpointPolicy()
            repository.syncTransportEndpointPolicy()
            val secondPolicy = transport.currentTikuEndpointPolicy()
            assertEquals(firstPolicy, secondPolicy)
            assertEquals(firstPolicy.hashCode(), secondPolicy.hashCode())

            repository.syncTransportEndpointPolicy(
                extraAllowed = Triple("https://192.168.1.20:8443/v1".toHttpUrl(), false, true),
            )
            val updatedPolicy = transport.currentTikuEndpointPolicy()
            assertNotEquals(firstPolicy, updatedPolicy)
        }

    private class MutableLicenseEngine : LicenseEngine {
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

    private object AlwaysEnabledGovernance : RemoteGovernanceRepository {
        override val disabledTools: StateFlow<Map<String, String?>> = MutableStateFlow(emptyMap())
        override val latestManifest: StateFlow<UpdateManifest?> = MutableStateFlow(null)

        override fun isToolDisabled(toolId: String): Boolean = false

        override fun disableReason(toolId: String): String? = null

        override suspend fun fetchAndApplyManifest(manifestUrl: String): AppResult<UpdateManifest> =
            AppResult.Failure(DomainError.Unsupported("unused"))

        override suspend fun applyManifest(manifest: UpdateManifest) = Unit
    }

    private object FakeSecretCipher : TikuSecretCipher {
        override fun encryptApiKey(modelId: String, plainApiKey: String): String = "enc:$plainApiKey"

        override fun decryptApiKey(modelId: String, ciphertext: String): String = ciphertext.removePrefix("enc:")

        override fun maskApiKey(plainApiKey: String): String = "****${plainApiKey.takeLast(4)}"
    }

    private object NoopHostCache : NativeHostCache {
        override fun load(key: String): ByteArray? = null

        override fun store(key: String, entryJson: ByteArray) = Unit
    }

    private object ImmediateDispatchers : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private companion object {
        const val FIXED_NOW_MS = 1_750_000_000_000L
        const val FIRST_QUERY_TOKENS = 60L
        const val TOTAL_EXPECTED_TOKENS = 95L

        const val CACHE_KEYS_OK = """{
            "api_version":"v1","ok":true,"data":{
                "normalization_version":"v1","prompt_version":"v1",
                "scope":"user","scope_key_hash":"hash_acc1",
                "exact_cache_key":"exact_q1",
                "audio_transcription_keys":[],
                "prepared":{"type":"single","title_text":"1+1=?","canonical_options":"A. 2"}
            }
        }"""

        const val SOLVE_SUCCESS_OK = """{
            "api_version":"v1","ok":true,"data":{
                "request_id":"r1","status":"answered","answer":"A",
                "cacheable":true,"latency_ms":120,
                "usage":{"input_tokens":50,"output_tokens":10,"total_tokens":60,"complete":true,
                "calls":[{"slot":"default","model_id":"m1","input_tokens":50,"output_tokens":10,
                "total_tokens":60,"usage_complete":true,"status":"ok","latency_ms":120}]}
            }
        }"""

        const val SOLVE_RATE_LIMITED_ERR = """{
            "api_version":"v1","ok":false,"error":{
                "code":"upstream_rate_limited","message":"rate limited","http_status":429,
                "details":{"partial_calls":[{"slot":"caption","model_id":"m_cap",
                "input_tokens":30,"output_tokens":5,"total_tokens":35,"usage_complete":true,
                "status":"ok","latency_ms":80}]}
            }
        }"""
    }
}
