package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine

import io.github.onprs.universitytoolbox.core.byebyeocsnative.ByebyeocsNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import java.util.UUID
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
 * 聚合原生内核的高层类型安全网关：
 * - 统一管理唯一 `chaoxing` 引擎句柄与 `tiku` L1 无状态运行时句柄的懒初始化；
 * - 所有阻塞调用均切至 IO 调度器，并在协程取消时同步触发 Go 侧 `Cancel(callId)`；
 * - 统一将结构化错误收敛为 [AppResult.Failure] 或 [TikuNativeResult.Failure]。
 */
@Singleton
class NativeCoreGateway @Inject constructor(
    private val bridge: ByebyeocsNativeBridge,
    private val hostTransport: OkHttpHostTransport,
    private val hostCache: NativeHostCache,
    val json: Json,
    private val dispatchers: DispatcherProvider,
) {
    private val initMutex = Mutex()
    private val cancelExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byebyeocs-cancel").apply { isDaemon = true }
    }
    private var hooksRegistered: Boolean = false
    private var cxHandle: Long = 0L
    private var tikuHandle: Long = 0L

    /** 对学习通协议引擎执行一次同步/分步命令并反序列化结果。 */
    suspend inline fun <reified T> invokeChaoxing(method: String, params: JsonElement? = null): AppResult<T> =
        when (val raw = invokeChaoxingRaw(method, params)) {
            is AppResult.Failure -> raw
            is AppResult.Success -> decodeChaoxingPayload(raw.data)
        }

    /** 将学习通原始响应载荷反序列化为强类型模型。 */
    inline fun <reified T> decodeChaoxingPayload(data: JsonElement): AppResult<T> = try {
        AppResult.Success(json.decodeFromJsonElement<T>(data))
    } catch (err: SerializationException) {
        AppResult.Failure(DomainError.Unknown("学习通响应反序列化失败: ${err.message}", cause = err))
    } catch (err: IllegalArgumentException) {
        AppResult.Failure(DomainError.Unknown("学习通响应字段异常: ${err.message}", cause = err))
    }

    /** 对学习通协议引擎执行命令并返回解包后的原始 `data` JSON 节点。 */
    suspend fun invokeChaoxingRaw(method: String, params: JsonElement? = null): AppResult<JsonElement> =
        withContext(dispatchers.io) {
            val handle = ensureChaoxingHandle()
                ?: return@withContext AppResult.Failure(DomainError.Unknown("原生学习通引擎初始化失败"))
            val callId = "cx-${UUID.randomUUID()}"
            val paramsJson = params?.let { json.encodeToString(JsonElement.serializer(), it) } ?: "{}"
            val cancelReg = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    cancelExecutor.execute { runCatching { bridge.cxCancel(handle, callId) } }
                }
            }
            try {
                currentCoroutineContext().ensureActive()
                val raw = bridge.cxInvoke(handle, callId, method, paramsJson)
                parseCxEnvelopeData(raw)
            } catch (cancel: CancellationException) {
                runCatching { bridge.cxCancel(handle, callId) }
                throw cancel
            } catch (err: UnsatisfiedLinkError) {
                AppResult.Failure(DomainError.Unsupported(err.message ?: "原生学习通库加载失败"))
            } catch (err: IllegalStateException) {
                AppResult.Failure(DomainError.Unknown(err.message ?: "原生学习通状态异常", cause = err))
            } catch (err: IllegalArgumentException) {
                AppResult.Failure(DomainError.Validation(err.message ?: "原生学习通参数异常"))
            } catch (err: SerializationException) {
                AppResult.Failure(DomainError.Unknown(err.message ?: "原生学习通响应解析失败", cause = err))
            } finally {
                cancelReg?.dispose()
            }
        }

    /** 更新学习通运行期并发与节流参数。 */
    suspend fun updateChaoxingPacing(pacing: CxPacingConfig): AppResult<Unit> = withContext(dispatchers.io) {
        val handle = ensureChaoxingHandle()
            ?: return@withContext AppResult.Failure(DomainError.Unknown("原生学习通引擎未就绪"))
        val paramsJson = json.encodeToString(pacing)
        val raw = runCatching {
            bridge.cxInvoke(handle, "cx-pacing-${UUID.randomUUID()}", "engine.update_pacing", paramsJson)
        }.getOrElse { err ->
            return@withContext AppResult.Failure(DomainError.Unknown(err.message ?: "更新节流配置失败", cause = err))
        }
        val env = runCatching { json.decodeFromString<CxEnvelope>(raw) }.getOrNull()
        if (env?.ok == true) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(mapCxError(env?.error))
        }
    }

    /** 查询密文字体参考库加载状态。 */
    suspend fun secretFontStatus(): AppResult<CxSecretFontStatus> = withContext(dispatchers.io) {
        runCatching {
            val raw = bridge.secretFontStatus()
            when (val dataRes = parseCxEnvelopeData(raw)) {
                is AppResult.Failure -> dataRes
                is AppResult.Success -> decodeChaoxingPayload<CxSecretFontStatus>(dataRes.data)
            }
        }.getOrElse { err ->
            AppResult.Failure(DomainError.Unknown(err.message ?: "查询字形参考库状态失败", cause = err))
        }
    }

    /** 从本地文件路径加载外置 `secretfont_reference.bin.gz`。 */
    suspend fun loadSecretFontReferenceFile(path: String): AppResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            val raw = bridge.secretFontLoadFile(path)
            val env = json.decodeFromString<CxEnvelope>(raw)
            if (env.ok) AppResult.Success(Unit) else AppResult.Failure(mapCxError(env.error))
        }.getOrElse { err ->
            AppResult.Failure(DomainError.Unknown(err.message ?: "加载字形参考库失败", cause = err))
        }
    }

    /** 主动释放进程级字形参考库内存（响应 `onTrimMemory` 或测验全部完成）。 */
    suspend fun releaseSecretFontReference() {
        withContext(dispatchers.io) {
            runCatching { bridge.secretFontRelease() }
        }
    }

    /** 对 L1 无状态题库运行时执行一次信封命令并反序列化结果。 */
    suspend inline fun <reified T> invokeTiku(
        method: String,
        payload: JsonElement? = null,
        timeoutMs: Long = DEFAULT_TIKU_TIMEOUT_MS,
    ): TikuNativeResult<T> = when (val raw = invokeTikuRaw(method, payload, timeoutMs)) {
        is TikuNativeResult.Failure -> raw
        is TikuNativeResult.Success -> decodeTikuPayload(raw.data)
    }

    inline fun <reified T> decodeTikuPayload(data: JsonElement): TikuNativeResult<T> = try {
        TikuNativeResult.Success(json.decodeFromJsonElement<T>(data))
    } catch (err: SerializationException) {
        TikuNativeResult.Failure(TikuError(code = "internal_error", message = err.message ?: "题库响应反序列化失败"))
    } catch (err: IllegalArgumentException) {
        TikuNativeResult.Failure(TikuError(code = "internal_error", message = err.message ?: "题库响应字段异常"))
    }

    /** 对 L1 无状态题库运行时执行命令并返回解包后的原始 `data` JSON 节点。 */
    suspend fun invokeTikuRaw(
        method: String,
        payload: JsonElement? = null,
        timeoutMs: Long = DEFAULT_TIKU_TIMEOUT_MS,
    ): TikuNativeResult<JsonElement> = withContext(dispatchers.io) {
        val handle = ensureTikuHandle()
            ?: return@withContext TikuNativeResult.Failure(
                TikuError(code = "internal_error", message = "原生题库运行时初始化失败"),
            )
        val callId = "tk-${UUID.randomUUID()}"
        val req = TikuEnvelopeRequest(
            callId = callId,
            method = method,
            timeoutMs = timeoutMs,
            payload = payload,
        )
        val reqJson = json.encodeToString(req)
        val cancelReg = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                cancelExecutor.execute { runCatching { bridge.tikuCancel(handle, callId) } }
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            decodeTikuEnvelope(bridge.tikuInvoke(handle, reqJson))
        } catch (cancel: CancellationException) {
            runCatching { bridge.tikuCancel(handle, callId) }
            throw cancel
        } catch (err: UnsatisfiedLinkError) {
            TikuNativeResult.Failure(TikuError(code = "native_unavailable", message = err.message ?: "原生题库库不可用"))
        } catch (err: IllegalStateException) {
            TikuNativeResult.Failure(TikuError(code = "internal_error", message = err.message ?: "原生题库状态异常"))
        } catch (err: IllegalArgumentException) {
            TikuNativeResult.Failure(TikuError(code = "invalid_argument", message = err.message ?: "原生题库参数异常"))
        } catch (err: SerializationException) {
            TikuNativeResult.Failure(TikuError(code = "internal_error", message = err.message ?: "原生题库响应解析失败"))
        } finally {
            cancelReg?.dispose()
        }
    }

    private fun decodeTikuEnvelope(raw: String): TikuNativeResult<JsonElement> {
        val env = json.decodeFromString<TikuEnvelopeResponse>(raw)
        return if (!env.ok || env.data == null) {
            TikuNativeResult.Failure(
                env.error ?: TikuError(code = "internal_error", message = "题库引擎返回异常响应"),
            )
        } else {
            TikuNativeResult.Success(env.data)
        }
    }

    private suspend fun ensureChaoxingHandle(): Long? = initMutex.withLock {
        if (cxHandle > 0L) return cxHandle
        ensureHooksLocked()
        val config = buildJsonObject {
            put(
                "capabilities",
                buildJsonObject {
                    put("allow_login", false)
                    put("allow_read", true)
                    put("allow_execute", true)
                    put("allow_submit_work", true)
                },
            )
            put(
                "pacing",
                buildJsonObject {
                    put("chapter_concurrency", DEFAULT_CHAPTER_CONCURRENCY)
                    put("request_interval_ms", DEFAULT_REQUEST_INTERVAL_MS)
                    put("request_interval_floor_ms", DEFAULT_REQUEST_INTERVAL_FLOOR_MS)
                },
            )
            put(
                "execution",
                buildJsonObject {
                    put("concurrency", DEFAULT_EXECUTION_CONCURRENCY)
                },
            )
        }
        val raw = runCatching {
            bridge.cxCreateEngine(json.encodeToString(JsonElement.serializer(), config))
        }.getOrNull() ?: return null
        val parsed = runCatching {
            val env = json.decodeFromString<CxEnvelope>(raw)
            if (env.ok && env.data != null) {
                json.decodeFromJsonElement<CxHandleResult>(env.data).handle
            } else {
                0L
            }
        }.getOrDefault(0L)
        if (parsed > 0L) {
            cxHandle = parsed
            return parsed
        }
        return null
    }

    private suspend fun ensureTikuHandle(): Long? = initMutex.withLock {
        if (tikuHandle > 0L) return tikuHandle
        ensureHooksLocked()
        val config = buildJsonObject {
            put(
                "limits",
                buildJsonObject {
                    put("concurrency", DEFAULT_TIKU_CONCURRENCY)
                    put("timeout_ms", DEFAULT_TIKU_TIMEOUT_MS)
                },
            )
        }
        val raw = runCatching {
            bridge.tikuCreateRuntime(json.encodeToString(JsonElement.serializer(), config))
        }.getOrNull() ?: return null
        val parsed = runCatching {
            val env = json.decodeFromString<TikuEnvelopeResponse>(raw)
            if (env.ok && env.data != null) {
                json.decodeFromJsonElement<CxHandleResult>(env.data).handle
            } else {
                0L
            }
        }.getOrDefault(0L)
        if (parsed > 0L) {
            tikuHandle = parsed
            return parsed
        }
        return null
    }

    private fun ensureHooksLocked() {
        if (hooksRegistered) return
        bridge.registerHostTransport(hostTransport)
        bridge.registerHostCache(hostCache)
        hooksRegistered = true
    }

    private fun parseCxEnvelopeData(raw: String): AppResult<JsonElement> {
        val env = runCatching { json.decodeFromString<CxEnvelope>(raw) }.getOrNull()
            ?: return AppResult.Failure(DomainError.Unknown("学习通引擎返回非法 JSON 信封"))
        if (!env.ok) {
            return AppResult.Failure(mapCxError(env.error))
        }
        val data = env.data
            ?: return AppResult.Failure(DomainError.Unknown("学习通引擎返回空数据载荷"))
        return AppResult.Success(data)
    }

    private fun mapCxError(error: CxError?): DomainError {
        if (error == null) return DomainError.Unknown("学习通引擎执行失败")
        val msg = error.message.ifBlank { error.code.ifBlank { "学习通协议请求失败" } }
        val tagged = StudyNativeErrorCodec.encode(error.failureClass, error.code, msg)
        return when (error.failureClass) {
            "identity_invalid", "forbidden" -> DomainError.Unauthorized(tagged)
            "rate_limited" -> DomainError.RateLimited(tagged, retryAfterMs = error.retryAfterMs.takeIf { it > 0L })
            "transient" -> DomainError.Network(tagged)
            "capability_missing" -> DomainError.Unsupported(tagged)
            else -> DomainError.Validation(tagged)
        }
    }

    companion object {
        private const val DEFAULT_CHAPTER_CONCURRENCY = 2
        private const val DEFAULT_REQUEST_INTERVAL_MS = 400L
        private const val DEFAULT_REQUEST_INTERVAL_FLOOR_MS = 150L
        private const val DEFAULT_EXECUTION_CONCURRENCY = 8
        private const val DEFAULT_TIKU_CONCURRENCY = 4
        const val DEFAULT_TIKU_TIMEOUT_MS = 90_000L
    }
}

sealed interface TikuNativeResult<out T> {
    data class Success<T>(val data: T) : TikuNativeResult<T>

    data class Failure(val error: TikuError) : TikuNativeResult<Nothing>
}

/**
 * 在 [DomainError.message] 中安全编码 Go 原生错误分类与机器码，供上层状态机精准判定风控、验证码与未知提交态。
 */
object StudyNativeErrorCodec {
    private const val PREFIX = "[CX:"

    fun encode(failureClass: String, code: String, detail: String): String {
        val cleanClass = failureClass.ifBlank { "unknown" }
        val cleanCode = code.ifBlank { "unknown" }
        return "$PREFIX$cleanClass|$cleanCode]$detail"
    }

    fun decode(rawMessage: String): ParsedNativeError {
        if (!rawMessage.startsWith(PREFIX)) {
            return ParsedNativeError(failureClass = "unknown", code = "unknown", detail = rawMessage)
        }
        val endIdx = rawMessage.indexOf(']')
        if (endIdx <= PREFIX.length) {
            return ParsedNativeError(failureClass = "unknown", code = "unknown", detail = rawMessage)
        }
        val meta = rawMessage.substring(PREFIX.length, endIdx)
        val detail = rawMessage.substring(endIdx + 1)
        val parts = meta.split('|', limit = 2)
        return ParsedNativeError(
            failureClass = parts.getOrElse(0) { "unknown" },
            code = parts.getOrElse(1) { "unknown" },
            detail = detail.ifBlank { rawMessage },
        )
    }
}

data class ParsedNativeError(val failureClass: String, val code: String, val detail: String)
