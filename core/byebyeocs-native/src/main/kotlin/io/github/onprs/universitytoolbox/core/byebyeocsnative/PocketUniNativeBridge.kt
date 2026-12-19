package io.github.onprs.universitytoolbox.core.byebyeocsnative

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 第二课堂（PocketUni）原生内核抽象契约，复用单一聚合 Go 运行时并支持 JVM 单测注入替身。
 */
interface PocketUniNativeBridge {
    fun registerHostTransport(transport: NativeHostTransport?)

    fun registerEventSink(sink: NativeHostEventSink?)

    fun createEngine(configJson: String): String

    fun invoke(handle: Long, callId: String, method: String, payloadJson: String): String

    fun cancel(handle: Long, callId: String): Boolean

    fun startJob(handle: Long, method: String, paramsJson: String): String

    fun pollEvents(handle: Long, jobId: String, afterSeq: Long, waitMs: Long): String

    fun stopJob(handle: Long, jobId: String): String

    fun closeEngine(handle: Long): String
}

/**
 * 面向 Android 运行时的第二课堂 JNI 桥接实现，委托共享单一动态库 [ByebyeocsJniBridge]。
 */
@Singleton
class JniPocketUniNativeBridge @Inject constructor() : PocketUniNativeBridge {
    override fun registerHostTransport(transport: NativeHostTransport?) {
        ByebyeocsJniBridge.setHostTransport(transport)
    }

    override fun registerEventSink(sink: NativeHostEventSink?) {
        ByebyeocsJniBridge.setPocketUniEventSink(sink)
    }

    override fun createEngine(configJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuCreateEngine(configJson.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun invoke(handle: Long, callId: String, method: String, payloadJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuInvoke(
            handle = handle,
            callId = callId.toByteArray(Charsets.UTF_8),
            method = method.toByteArray(Charsets.UTF_8),
            payloadJson = payloadJson.toByteArray(Charsets.UTF_8),
        ).toString(Charsets.UTF_8)
    }

    override fun cancel(handle: Long, callId: String): Boolean {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuCancel(handle, callId.toByteArray(Charsets.UTF_8))
    }

    override fun startJob(handle: Long, method: String, paramsJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuStartJob(
            handle = handle,
            method = method.toByteArray(Charsets.UTF_8),
            paramsJson = paramsJson.toByteArray(Charsets.UTF_8),
        ).toString(Charsets.UTF_8)
    }

    override fun pollEvents(handle: Long, jobId: String, afterSeq: Long, waitMs: Long): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuPollEvents(
            handle = handle,
            jobId = jobId.toByteArray(Charsets.UTF_8),
            afterSeq = afterSeq,
            waitMs = waitMs,
        ).toString(Charsets.UTF_8)
    }

    override fun stopJob(handle: Long, jobId: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuStopJob(
            handle = handle,
            jobId = jobId.toByteArray(Charsets.UTF_8),
        ).toString(Charsets.UTF_8)
    }

    override fun closeEngine(handle: Long): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativePuCloseEngine(handle).toString(Charsets.UTF_8)
    }
}
