package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine

import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostEventSink
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.byebyeocsnative.PocketUniNativeBridge
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

/**
 * 原生引擎推送的单条后台任务事件（附带来源句柄与已解析信封）。
 */
data class PocketUniEngineEvent(val handle: Long, val accountId: String?, val event: PuJobEventDto)

/**
 * 在 [DomainError.message] 中安全编码 PocketUni 原生机器码，便于上层精准识别手机号校验、材料缺失与登录失效。
 */
object PocketUniNativeErrorCodec {
    private const val PREFIX = "[PU:"

    const val CODE_MOBILE_VERIFICATION = "mobile_verification_required"
    const val CODE_MATERIALS_REQUIRED = "materials_required"
    const val CODE_UNAUTHORIZED = "unauthorized"
    const val CODE_RATE_LIMITED = "rate_limited"
    const val CODE_TIMEOUT = "timeout"
    const val CODE_CANCELLED = "cancelled"
    const val CODE_NATIVE_UNAVAILABLE = "native_unavailable"
    const val CODE_PROTOCOL_ERROR = "protocol_error"
    const val CODE_ACCESS_DENIED = "access_denied"
    const val CODE_LOGIN_REQUIRED = "login_required"
    const val CODE_ACCOUNT_NOT_FOUND = "account_not_found"
    const val CODE_INVALID_LOGIN_INPUT = "invalid_login_input"
    const val CODE_ACCOUNT_QUOTA_EXCEEDED = "account_quota_exceeded"
    const val CODE_CREDENTIAL_ENCRYPT_FAILED = "credential_encrypt_failed"
    const val CODE_TOKEN_ENCRYPT_FAILED = "token_encrypt_failed"
    const val CODE_ACCOUNT_ENGINE_INACTIVE = "account_engine_inactive"

    fun encode(code: String, detail: String): String {
        val cleanCode = code.ifBlank { "unknown" }
        return "$PREFIX$cleanCode]$detail"
    }

    fun decode(rawMessage: String): Pair<String, String> {
        if (!rawMessage.startsWith(PREFIX)) return "unknown" to rawMessage
        val endIdx = rawMessage.indexOf(']')
        if (endIdx <= PREFIX.length) return "unknown" to rawMessage
        val code = rawMessage.substring(PREFIX.length, endIdx)
        val detail = rawMessage.substring(endIdx + 1)
        return code to detail
    }
}

/**
 * 第二课堂原生 Go 内核高层类型安全网关：
 * - 按账号 ID 隔离管理多套 Go `bridge.Engine` 句柄（外加共享匿名句柄供学校搜索使用）；
 * - 所有阻塞 JNI 调用统一在 IO 调度器执行，协程取消时同步触发 Go 侧协作式取消；
 * - 接管宿主 OkHttp 传输与实时后台抢活动事件流推送。
 */
@Singleton
class PocketUniNativeGateway @Inject constructor(
    private val bridge: PocketUniNativeBridge,
    private val hostTransport: OkHttpHostTransport,
    val json: Json,
    private val dispatchers: DispatcherProvider,
) {
    private val initMutex = Mutex()
    private val cancelExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "pocketuni-cancel").apply { isDaemon = true }
    }
    private val accountHandles = ConcurrentHashMap<String, Long>()
    private val handleToAccount = ConcurrentHashMap<Long, String>()

    @Volatile
    private var hooksRegistered: Boolean = false

    @Volatile
    private var anonymousHandle: Long = 0L

    private val mutableJobEvents = MutableSharedFlow<PocketUniEngineEvent>(
        replay = 0,
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val jobEvents: SharedFlow<PocketUniEngineEvent> = mutableJobEvents.asSharedFlow()

    /** 在匿名引擎上执行无需鉴权的命令（例如学校列表查询）。 */
    suspend inline fun <reified T> invokeAnonymous(method: String, payload: JsonElement? = null): AppResult<T> =
        when (val raw = invokeAnonymousRaw(method, payload)) {
            is AppResult.Failure -> raw
            is AppResult.Success -> decodePayload(raw.data)
        }

    /** 在指定账号隔离引擎上执行命令并反序列化结果。 */
    suspend inline fun <reified T> invokeForAccount(
        accountId: String,
        method: String,
        payload: JsonElement? = null,
        device: String = DEFAULT_DEVICE,
    ): AppResult<T> = when (val raw = invokeAccountRaw(accountId, method, payload, device)) {
        is AppResult.Failure -> raw
        is AppResult.Success -> decodePayload(raw.data)
    }

    /** 在指定账号隔离引擎上执行原始命令并保留完整桥接错误（含 details，适用于登录手机号引导与报名材料缺口）。 */
    suspend fun invokeAccountWithBridgeError(
        accountId: String,
        method: String,
        payload: JsonElement? = null,
        device: String = DEFAULT_DEVICE,
    ): PuNativeCallResult = withContext(dispatchers.io) {
        val handle = ensureAccountHandle(accountId, device)
            ?: return@withContext PuNativeCallResult.Failure(
                PuBridgeError(code = PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE, message = ""),
            )
        executeInvoke(handle, method, payload)
    }

    inline fun <reified T> decodePayload(data: JsonElement): AppResult<T> = try {
        AppResult.Success(json.decodeFromJsonElement<T>(data))
    } catch (err: SerializationException) {
        AppResult.Failure(
            DomainError.Unknown(
                PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_PROTOCOL_ERROR, err.message.orEmpty()),
                cause = err,
            ),
        )
    } catch (err: IllegalArgumentException) {
        AppResult.Failure(
            DomainError.Unknown(
                PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_PROTOCOL_ERROR, err.message.orEmpty()),
                cause = err,
            ),
        )
    }

    suspend fun invokeAnonymousRaw(method: String, payload: JsonElement? = null): AppResult<JsonElement> =
        withContext(dispatchers.io) {
            val handle = ensureAnonymousHandle()
                ?: return@withContext AppResult.Failure(
                    DomainError.Unsupported(
                        PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE, ""),
                    ),
                )
            when (val res = executeInvoke(handle, method, payload)) {
                is PuNativeCallResult.Success -> AppResult.Success(res.data)
                is PuNativeCallResult.Failure -> AppResult.Failure(mapBridgeError(res.error))
            }
        }

    suspend fun invokeAccountRaw(
        accountId: String,
        method: String,
        payload: JsonElement? = null,
        device: String = DEFAULT_DEVICE,
    ): AppResult<JsonElement> = when (val res = invokeAccountWithBridgeError(accountId, method, payload, device)) {
        is PuNativeCallResult.Success -> AppResult.Success(res.data)
        is PuNativeCallResult.Failure -> AppResult.Failure(mapBridgeError(res.error))
    }

    /** 在指定账号隔离引擎上启动托管自动抢活动后台任务。 */
    suspend fun startGrabJob(
        accountId: String,
        params: PuGrabJobParamsDto,
        device: String = DEFAULT_DEVICE,
    ): AppResult<PuJobStartResultDto> = withContext(dispatchers.io) {
        val handle = ensureAccountHandle(accountId, device)
            ?: return@withContext AppResult.Failure(
                DomainError.Unsupported(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE, ""),
                ),
            )
        val paramsJson = json.encodeToString(PuGrabJobParamsDto.serializer(), params)
        val raw = runCatching { bridge.startJob(handle, METHOD_GRAB_RUN, paramsJson) }
            .getOrElse { err ->
                return@withContext AppResult.Failure(DomainError.Unknown(err.message.orEmpty(), cause = err))
            }
        when (val parsed = parseEnvelope(raw)) {
            is PuNativeCallResult.Success -> decodePayload(parsed.data)
            is PuNativeCallResult.Failure -> AppResult.Failure(mapBridgeError(parsed.error))
        }
    }

    /** 按序号长轮询指定账号引擎下的抢活动任务事件（经由 `grab.poll` 支持 `callID` 实时协作式取消）。 */
    suspend fun pollGrabEvents(
        accountId: String,
        jobId: String,
        afterSeq: Long,
        waitMs: Long,
    ): AppResult<PuJobPollResultDto> = withContext(dispatchers.io) {
        val handle = accountHandles[accountId]
            ?: return@withContext AppResult.Failure(
                DomainError.NotFound(
                    PocketUniNativeErrorCodec.encode(PocketUniNativeErrorCodec.CODE_ACCOUNT_ENGINE_INACTIVE, ""),
                ),
            )
        val payload = buildJsonObject {
            put("job_id", jobId)
            put("after_seq", afterSeq)
            put("wait_ms", waitMs)
        }
        when (val parsed = executeInvoke(handle, METHOD_GRAB_POLL, payload)) {
            is PuNativeCallResult.Success -> decodePayload(parsed.data)
            is PuNativeCallResult.Failure -> AppResult.Failure(mapBridgeError(parsed.error))
        }
    }

    /** 停止指定账号引擎下正在运行的抢活动任务。 */
    suspend fun stopGrabJob(accountId: String, jobId: String): AppResult<Unit> = withContext(dispatchers.io) {
        val handle = accountHandles[accountId] ?: return@withContext AppResult.Success(Unit)
        val raw = runCatching { bridge.stopJob(handle, jobId) }
            .getOrElse { err ->
                return@withContext AppResult.Failure(DomainError.Unknown(err.message.orEmpty(), cause = err))
            }
        when (val parsed = parseEnvelope(raw)) {
            is PuNativeCallResult.Success -> AppResult.Success(Unit)
            is PuNativeCallResult.Failure -> AppResult.Failure(mapBridgeError(parsed.error))
        }
    }

    /** 关闭并释放指定账号的 Go 引擎实例（退出登录或删除账号时调用）。 */
    suspend fun closeAccountEngine(accountId: String) {
        withContext(dispatchers.io) {
            val removed = initMutex.withLock {
                val h = accountHandles.remove(accountId)
                if (h != null) {
                    handleToAccount.remove(h)
                }
                h
            }
            if (removed != null && removed > 0L) {
                runCatching { bridge.closeEngine(removed) }
            }
        }
    }

    private suspend fun executeInvoke(handle: Long, method: String, payload: JsonElement?): PuNativeCallResult {
        val callId = "pu-${UUID.randomUUID()}"
        val payloadJson = payload?.let { json.encodeToString(JsonElement.serializer(), it) } ?: "{}"
        val cancelReg = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                cancelExecutor.execute { runCatching { bridge.cancel(handle, callId) } }
            }
        }
        return try {
            currentCoroutineContext().ensureActive()
            parseEnvelope(bridge.invoke(handle, callId, method, payloadJson))
        } catch (cancel: CancellationException) {
            runCatching { bridge.cancel(handle, callId) }
            throw cancel
        } catch (err: UnsatisfiedLinkError) {
            PuNativeCallResult.Failure(
                PuBridgeError(
                    code = PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE,
                    message = err.message.orEmpty(),
                ),
            )
        } catch (err: IllegalStateException) {
            PuNativeCallResult.Failure(
                PuBridgeError(code = "internal_error", message = err.message.orEmpty()),
            )
        } catch (err: SerializationException) {
            PuNativeCallResult.Failure(
                PuBridgeError(code = PocketUniNativeErrorCodec.CODE_PROTOCOL_ERROR, message = err.message.orEmpty()),
            )
        } finally {
            cancelReg?.dispose()
        }
    }

    private suspend fun ensureAnonymousHandle(): Long? = initMutex.withLock {
        if (anonymousHandle > 0L) return anonymousHandle
        ensureHooksLocked()
        val created = createEngineLocked(device = DEFAULT_DEVICE)
        if (created != null && created > 0L) {
            anonymousHandle = created
        }
        created
    }

    private suspend fun ensureAccountHandle(accountId: String, device: String): Long? = initMutex.withLock {
        accountHandles[accountId]?.takeIf { it > 0L }?.let { return it }
        ensureHooksLocked()
        val created = createEngineLocked(device = normalizeDevice(device))
        if (created != null && created > 0L) {
            accountHandles[accountId] = created
            handleToAccount[created] = accountId
        }
        created
    }

    private fun createEngineLocked(device: String): Long? {
        val config = buildJsonObject {
            put("device", normalizeDevice(device))
            put("timeout_ms", DEFAULT_TIMEOUT_MS)
            put("auto_relogin", true)
        }
        val raw = runCatching {
            bridge.createEngine(json.encodeToString(JsonElement.serializer(), config))
        }.getOrNull() ?: return null
        val env = runCatching { json.decodeFromString<PuEnvelopeResponse>(raw) }.getOrNull() ?: return null
        if (!env.ok || env.data == null) return null
        return runCatching { json.decodeFromJsonElement<PuHandleResult>(env.data).handle }.getOrNull()
    }

    private fun ensureHooksLocked() {
        if (hooksRegistered) return
        bridge.registerHostTransport(hostTransport)
        bridge.registerEventSink(
            NativeHostEventSink { handle, eventBytes ->
                val raw = eventBytes.toString(Charsets.UTF_8)
                val event = runCatching { json.decodeFromString<PuJobEventDto>(raw) }.getOrNull()
                    ?: return@NativeHostEventSink
                mutableJobEvents.tryEmit(
                    PocketUniEngineEvent(
                        handle = handle,
                        accountId = handleToAccount[handle],
                        event = event,
                    ),
                )
            },
        )
        hooksRegistered = true
    }

    private fun parseEnvelope(raw: String): PuNativeCallResult {
        val env = runCatching { json.decodeFromString<PuEnvelopeResponse>(raw) }.getOrNull()
            ?: return PuNativeCallResult.Failure(
                PuBridgeError(code = PocketUniNativeErrorCodec.CODE_PROTOCOL_ERROR, message = ""),
            )
        if (!env.ok) {
            return PuNativeCallResult.Failure(
                env.error ?: PuBridgeError(code = "internal_error", message = ""),
            )
        }
        val data = env.data ?: buildJsonObject {}
        return PuNativeCallResult.Success(data)
    }

    fun mapBridgeError(error: PuBridgeError): DomainError {
        val msg = error.message
        val tagged = PocketUniNativeErrorCodec.encode(error.code, msg)
        return when (error.code) {
            PocketUniNativeErrorCodec.CODE_UNAUTHORIZED,
            PocketUniNativeErrorCodec.CODE_MOBILE_VERIFICATION,
            -> DomainError.Unauthorized(tagged)
            PocketUniNativeErrorCodec.CODE_RATE_LIMITED -> DomainError.RateLimited(tagged)
            PocketUniNativeErrorCodec.CODE_TIMEOUT,
            "transport_error",
            -> DomainError.Network(tagged, httpCode = error.httpStatus.takeIf { it > 0 })
            PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE -> DomainError.Unsupported(tagged)
            "job_not_found" -> DomainError.NotFound(tagged)
            "invalid_request",
            "invalid_config",
            PocketUniNativeErrorCodec.CODE_MATERIALS_REQUIRED,
            -> DomainError.Validation(tagged)
            else -> DomainError.Unknown(tagged)
        }
    }

    companion object {
        const val DEFAULT_DEVICE = "pc"
        private const val METHOD_GRAB_RUN = "grab.run"
        private const val METHOD_GRAB_POLL = "grab.poll"
        private const val DEFAULT_TIMEOUT_MS = 30_000
        private const val EVENT_BUFFER_CAPACITY = 128

        /** 统一收敛设备标识为口袋校园登录接口实测合法的 `pc`，兼容旧库中历史遗留值。 */
        fun normalizeDevice(@Suppress("UNUSED_PARAMETER") raw: String?): String = DEFAULT_DEVICE
    }
}

sealed interface PuNativeCallResult {
    data class Success(val data: JsonElement) : PuNativeCallResult

    data class Failure(val error: PuBridgeError) : PuNativeCallResult
}
