package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import io.github.onprs.universitytoolbox.core.byebyeocsnative.ByebyeocsNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostTransport

/**
 * 供刷课与题库模块 JVM 单测使用的内存原生桥接替身，可拦截记录所有 Chaoxing/Tiku 方法与取消调用。
 */
internal class FakeByebyeocsNativeBridge : ByebyeocsNativeBridge {
    val cxCalls = mutableListOf<Pair<String, String>>()
    val tikuCalls = mutableListOf<String>()
    val cxCancelCalls = mutableListOf<String>()
    val tikuCancelCalls = mutableListOf<String>()
    var fontLoaded: Boolean = false
    var fontLoadCalls: Int = 0
    var fontReleaseCalls: Int = 0

    var cxHandler: (method: String, paramsJson: String) -> String = { method, _ ->
        """{"schema_version":"v1","ok":false,"error":{"code":"unhandled","class":"validation","message":"$method"}}"""
    }
    var tikuHandler: (reqJson: String) -> String = {
        """{"api_version":"v1","ok":false,"error":{"code":"unhandled","message":"unhandled"}}"""
    }

    override fun abiVersion(): Int = 1

    override fun registerHostTransport(transport: NativeHostTransport?) = Unit

    override fun registerHostCache(cache: NativeHostCache?) = Unit

    override fun cxCreateEngine(configJson: String): String =
        """{"schema_version":"v1","ok":true,"data":{"handle":101}}"""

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
        fontLoadCalls++
        fontLoaded = true
        return """{"schema_version":"v1","ok":true,"data":{"loaded":true}}"""
    }

    override fun secretFontRelease(): String {
        fontReleaseCalls++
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
