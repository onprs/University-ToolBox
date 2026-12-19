package io.github.onprs.universitytoolbox.core.byebyeocsnative.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.github.onprs.universitytoolbox.core.byebyeocsnative.ByebyeocsNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.JniByebyeocsNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.JniPocketUniNativeBridge
import io.github.onprs.universitytoolbox.core.byebyeocsnative.PocketUniNativeBridge
import javax.inject.Singleton

/**
 * 聚合原生内核模块 Hilt 依赖绑定。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ByebyeocsNativeModule {
    @Binds
    @Singleton
    abstract fun bindNativeBridge(impl: JniByebyeocsNativeBridge): ByebyeocsNativeBridge

    @Binds
    @Singleton
    abstract fun bindPocketUniNativeBridge(impl: JniPocketUniNativeBridge): PocketUniNativeBridge
}
