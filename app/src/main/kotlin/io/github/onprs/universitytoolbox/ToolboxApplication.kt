package io.github.onprs.universitytoolbox

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.android.HiltAndroidApp
import io.github.onprs.universitytoolbox.core.common.dispatcher.ApplicationScope
import io.github.onprs.universitytoolbox.core.network.ImageCompatRequestInterceptor
import io.github.onprs.universitytoolbox.core.network.RootHttpClient
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetManager
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * 宿主应用入口：初始化 Hilt 根容器、共享连接池的 Coil 3 图片加载器以及低内存缓存释放钩子。
 */
@HiltAndroidApp
class ToolboxApplication :
    Application(),
    SingletonImageLoader.Factory {

    @Inject
    @field:RootHttpClient
    lateinit var rootHttpClientProvider: Provider<OkHttpClient>

    @Inject
    lateinit var secretFontAssetManagerProvider: Provider<SecretFontAssetManager>

    @Inject
    @field:ApplicationScope
    lateinit var applicationScopeProvider: Provider<CoroutineScope>

    private val imageHttpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        rootHttpClientProvider.get().newBuilder()
            .addInterceptor(ImageCompatRequestInterceptor())
            .build()
    }

    override fun newImageLoader(context: Context): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(OkHttpNetworkFetcherFactory(callFactory = { imageHttpClient }))
        }
        .build()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && ::secretFontAssetManagerProvider.isInitialized) {
            val manager = secretFontAssetManagerProvider.get()
            if (manager.state.value.isLoadedInMemory && ::applicationScopeProvider.isInitialized) {
                applicationScopeProvider.get().launch {
                    manager.releaseMemoryIfLoaded()
                }
            }
        }
    }
}
