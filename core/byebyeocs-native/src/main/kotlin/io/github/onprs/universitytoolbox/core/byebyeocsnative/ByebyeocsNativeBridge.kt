package io.github.onprs.universitytoolbox.core.byebyeocsnative

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聚合原生内核的高层抽象契约，便于业务层通过 Hilt 注入并在 JVM 单测中使用替身替换。
 */
interface ByebyeocsNativeBridge {
    fun abiVersion(): Int

    fun registerHostTransport(transport: NativeHostTransport?)

    fun registerHostCache(cache: NativeHostCache?)

    fun cxCreateEngine(configJson: String): String

    fun cxInvoke(handle: Long, callId: String, method: String, paramsJson: String): String

    fun cxCancel(handle: Long, id: String): String

    fun cxCloseEngine(handle: Long): String

    fun secretFontStatus(): String

    fun secretFontLoadFile(path: String): String

    fun secretFontRelease(): String

    fun tikuCreateRuntime(configJson: String): String

    fun tikuInvoke(handle: Long, reqJson: String): String

    fun tikuCancel(handle: Long, callId: String): Boolean

    fun tikuCloseRuntime(handle: Long)
}

/**
 * 面向 Android 运行时的默认 JNI 实现，所有调用直接委托给 [ByebyeocsJniBridge]。
 */
@Singleton
class JniByebyeocsNativeBridge @Inject constructor() : ByebyeocsNativeBridge {
    override fun abiVersion(): Int {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeAbiVersion()
    }

    override fun registerHostTransport(transport: NativeHostTransport?) {
        ByebyeocsJniBridge.setHostTransport(transport)
    }

    override fun registerHostCache(cache: NativeHostCache?) {
        ByebyeocsJniBridge.setHostCache(cache)
    }

    override fun cxCreateEngine(configJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeCxCreateEngine(configJson.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun cxInvoke(handle: Long, callId: String, method: String, paramsJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeCxInvoke(
            handle = handle,
            callId = callId.toByteArray(Charsets.UTF_8),
            method = method.toByteArray(Charsets.UTF_8),
            paramsJson = paramsJson.toByteArray(Charsets.UTF_8),
        ).toString(Charsets.UTF_8)
    }

    override fun cxCancel(handle: Long, id: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeCxCancel(handle, id.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun cxCloseEngine(handle: Long): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeCxCloseEngine(handle).toString(Charsets.UTF_8)
    }

    override fun secretFontStatus(): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeSecretFontStatus().toString(Charsets.UTF_8)
    }

    override fun secretFontLoadFile(path: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeSecretFontLoadFile(path.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun secretFontRelease(): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeSecretFontRelease().toString(Charsets.UTF_8)
    }

    override fun tikuCreateRuntime(configJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeTikuCreateRuntime(configJson.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun tikuInvoke(handle: Long, reqJson: String): String {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeTikuInvoke(handle, reqJson.toByteArray(Charsets.UTF_8))
            .toString(Charsets.UTF_8)
    }

    override fun tikuCancel(handle: Long, callId: String): Boolean {
        ByebyeocsJniBridge.ensureLoaded()
        return ByebyeocsJniBridge.nativeTikuCancel(handle, callId.toByteArray(Charsets.UTF_8))
    }

    override fun tikuCloseRuntime(handle: Long) {
        ByebyeocsJniBridge.ensureLoaded()
        ByebyeocsJniBridge.nativeTikuCloseRuntime(handle)
    }
}
