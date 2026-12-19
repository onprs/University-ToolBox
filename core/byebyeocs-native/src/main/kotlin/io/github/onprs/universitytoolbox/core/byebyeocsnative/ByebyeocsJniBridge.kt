package io.github.onprs.universitytoolbox.core.byebyeocsnative

import androidx.annotation.Keep
import java.util.concurrent.atomic.AtomicReference

/**
 * 宿主向 Go 原生内核提供的单跳 HTTP 传输与协作式取消回调契约。
 */
interface NativeHostTransport {
    fun execute(channel: String, hopId: String, requestJson: ByteArray): ByteArray

    fun cancel(hopId: String)
}

/**
 * 宿主向学习通内核提供的章节卡片页码目录持久化回调契约。
 */
interface NativeHostCache {
    fun load(key: String): ByteArray?

    fun store(key: String, entryJson: ByteArray)
}

/**
 * 宿主接收学习通后台托管任务事件流的回调契约。
 */
fun interface NativeHostEventSink {
    fun onEvent(handle: Long, eventJson: ByteArray)
}

/**
 * 聚合原生动态库 `libbyebyeocs_core.so` 的唯一 JNI 入口与反向回调锚点。
 * 类名、包名与静态方法签名须与 `native/byebyeocs-core/jni_android.c` 保持完全一致。
 */
@Keep
@Suppress("TooManyFunctions")
object ByebyeocsJniBridge {
    private const val LIBRARY_NAME = "byebyeocs_core"

    private val transportRef = AtomicReference<NativeHostTransport?>(null)
    private val cacheRef = AtomicReference<NativeHostCache?>(null)
    private val eventSinkRef = AtomicReference<NativeHostEventSink?>(null)
    private val pocketUniEventSinkRef = AtomicReference<NativeHostEventSink?>(null)

    @Volatile
    private var loaded: Boolean = false

    @Volatile
    private var loadError: Throwable? = null

    private val loadLock = Any()

    /** 确保原生库已加载；失败时抛出包含具体原因的 [UnsatisfiedLinkError]。 */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            try {
                System.loadLibrary(LIBRARY_NAME)
                loaded = true
                loadError = null
            } catch (err: UnsatisfiedLinkError) {
                loadError = err
                throw err
            }
        }
    }

    /** 检查当前运行环境是否成功加载原生库（JVM 单元测试中为 false）。 */
    fun isLoaded(): Boolean = loaded

    fun lastLoadError(): Throwable? = loadError

    fun setHostTransport(transport: NativeHostTransport?) {
        transportRef.set(transport)
    }

    fun setHostCache(cache: NativeHostCache?) {
        cacheRef.set(cache)
    }

    fun setHostEventSink(sink: NativeHostEventSink?) {
        eventSinkRef.set(sink)
    }

    fun setPocketUniEventSink(sink: NativeHostEventSink?) {
        pocketUniEventSinkRef.set(sink)
    }

    /** 供 C/JNI 层回调的单跳 HTTP 执行入口。 */
    @Keep
    @JvmStatic
    fun onHostHttpRequest(channel: String, hopId: String, requestJson: ByteArray): ByteArray {
        val handler = transportRef.get()
            ?: error("宿主 HTTP 传输器尚未注册")
        return handler.execute(channel, hopId, requestJson)
    }

    /** 供 C/JNI 层回调的在途单跳 HTTP 取消入口（触发 OkHttp Call.cancel）。 */
    @Keep
    @JvmStatic
    fun onHostHttpCancel(hopId: String) {
        transportRef.get()?.cancel(hopId)
    }

    /** 供 C/JNI 层回调的章节目录缓存读取入口（二进制 UTF-8 键）；未命中返回 null。 */
    @Keep
    @JvmStatic
    fun onHostCacheLoad(key: ByteArray): ByteArray? = cacheRef.get()?.load(key.toString(Charsets.UTF_8))

    /** 供 C/JNI 层回调的章节目录缓存写入入口（二进制 UTF-8 键）。 */
    @Keep
    @JvmStatic
    fun onHostCacheStore(key: ByteArray, entryJson: ByteArray) {
        cacheRef.get()?.store(key.toString(Charsets.UTF_8), entryJson)
    }

    /** 供 C/JNI 层回调的托管后台任务事件推送入口。 */
    @Keep
    @JvmStatic
    fun onHostEvent(handle: Long, eventJson: ByteArray) {
        eventSinkRef.get()?.onEvent(handle, eventJson)
    }

    /** 供 C/JNI 层回调的第二课堂抢活动后台任务事件推送入口。 */
    @Keep
    @JvmStatic
    fun onPocketUniEvent(handle: Long, eventJson: ByteArray) {
        pocketUniEventSinkRef.get()?.onEvent(handle, eventJson)
    }

    @Keep
    @JvmStatic
    external fun nativeAbiVersion(): Int

    @Keep
    @JvmStatic
    external fun nativeCxCreateEngine(configJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeCxInvoke(handle: Long, callId: ByteArray, method: ByteArray, paramsJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeCxCancel(handle: Long, id: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeCxStartJob(handle: Long, method: ByteArray, paramsJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeCxPollEvents(handle: Long, jobId: ByteArray, afterSeq: Long, waitMs: Long): ByteArray

    @Keep
    @JvmStatic
    external fun nativeCxCloseEngine(handle: Long): ByteArray

    @Keep
    @JvmStatic
    external fun nativeSecretFontStatus(): ByteArray

    @Keep
    @JvmStatic
    external fun nativeSecretFontLoadFile(path: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeSecretFontRelease(): ByteArray

    @Keep
    @JvmStatic
    external fun nativeTikuCreateRuntime(configJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeTikuInvoke(handle: Long, reqJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativeTikuCancel(handle: Long, callId: ByteArray): Boolean

    @Keep
    @JvmStatic
    external fun nativeTikuCloseRuntime(handle: Long)

    @Keep
    @JvmStatic
    external fun nativePuCreateEngine(configJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativePuInvoke(handle: Long, callId: ByteArray, method: ByteArray, payloadJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativePuCancel(handle: Long, callId: ByteArray): Boolean

    @Keep
    @JvmStatic
    external fun nativePuStartJob(handle: Long, method: ByteArray, paramsJson: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativePuPollEvents(handle: Long, jobId: ByteArray, afterSeq: Long, waitMs: Long): ByteArray

    @Keep
    @JvmStatic
    external fun nativePuStopJob(handle: Long, jobId: ByteArray): ByteArray

    @Keep
    @JvmStatic
    external fun nativePuCloseEngine(handle: Long): ByteArray
}
