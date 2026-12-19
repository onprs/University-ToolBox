package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import io.github.onprs.universitytoolbox.core.byebyeocsnative.ByebyeocsNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostTransport
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * 供刷课与题库模块 JVM 单测使用的内存原生桥接替身，可拦截记录所有 Chaoxing/Tiku 方法与取消调用。
 */
internal class FakeByebyeocsNativeBridge : ByebyeocsNativeBridge {
    val cxCalls = CopyOnWriteArrayList<Pair<String, String>>()
    val tikuCalls = CopyOnWriteArrayList<String>()
    val cxCancelCalls = CopyOnWriteArrayList<String>()
    val tikuCancelCalls = CopyOnWriteArrayList<String>()

    @Volatile var lastCxCreateConfigJson: String? = null

    @Volatile var fontLoaded: Boolean = false
    private val fontLoadCount = AtomicInteger(0)
    private val fontReleaseCount = AtomicInteger(0)
    val fontLoadCalls: Int get() = fontLoadCount.get()
    val fontReleaseCalls: Int get() = fontReleaseCount.get()

    @Volatile var cxHandler: (method: String, paramsJson: String) -> String = { method, _ ->
        """{"schema_version":"v1","ok":false,"error":{"code":"unhandled","class":"validation","message":"$method"}}"""
    }

    @Volatile var tikuHandler: (reqJson: String) -> String = {
        """{"api_version":"v1","ok":false,"error":{"code":"unhandled","message":"unhandled"}}"""
    }

    override fun abiVersion(): Int = 1

    override fun registerHostTransport(transport: NativeHostTransport?) = Unit

    override fun registerHostCache(cache: NativeHostCache?) = Unit

    override fun cxCreateEngine(configJson: String): String {
        lastCxCreateConfigJson = configJson
        return """{"schema_version":"v1","ok":true,"data":{"handle":101}}"""
    }

    override fun cxInvoke(handle: Long, callId: String, method: String, paramsJson: String): String {
        cxCalls.add(method to paramsJson)
        return cxHandler(method, paramsJson)
    }

    override fun cxCancel(handle: Long, id: String): String {
        cxCancelCalls.add(id)
        return """{"schema_version":"v1","ok":true,"data":{"cancelled":true}}"""
    }

    override fun cxCloseEngine(handle: Long): String = """{"schema_version":"v1","ok":true,"data":{"closed":true}}"""

    override fun secretFontStatus(): String {
        val flags = """"embedded":false,"default_loaded":$fontLoaded,"engine_loaded":$fontLoaded"""
        return """{"schema_version":"v1","ok":true,"data":{$flags}}"""
    }

    override fun secretFontLoadFile(path: String): String {
        fontLoadCount.incrementAndGet()
        fontLoaded = true
        return """{"schema_version":"v1","ok":true,"data":{"loaded":true}}"""
    }

    override fun secretFontRelease(): String {
        fontReleaseCount.incrementAndGet()
        fontLoaded = false
        return """{"schema_version":"v1","ok":true,"data":{"released":true}}"""
    }

    override fun tikuCreateRuntime(configJson: String): String =
        """{"api_version":"v1","ok":true,"data":{"handle":202}}"""

    override fun tikuInvoke(handle: Long, reqJson: String): String {
        tikuCalls.add(reqJson)
        return tikuHandler(reqJson)
    }

    override fun tikuCancel(handle: Long, callId: String): Boolean {
        tikuCancelCalls.add(callId)
        return true
    }

    override fun tikuCloseRuntime(handle: Long) = Unit
}
