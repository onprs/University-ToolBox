package io.github.onprs.universitytoolbox.feature.schoolrun.impl.di

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.network.RootHttpClient
import io.github.onprs.universitytoolbox.core.tool.api.EntryProviderInstaller
import io.github.onprs.universitytoolbox.core.tool.api.ToolCategory
import io.github.onprs.universitytoolbox.core.tool.api.ToolDescriptor
import io.github.onprs.universitytoolbox.core.tool.api.ToolIconKey
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SCHOOLRUN_TOOL_ID
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SchoolRunNavKey
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountDao
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunDatabase
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunLedgerDao
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunSecretCipher
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.TinkSchoolRunSecretCipher
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.OkHttpSchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunApiClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunHttpClient
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.installSchoolRunEntries
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * 模拟校园跑模块 Hilt 依赖装配与工具自注册模块。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SchoolRunModule {
    @Binds
    @Singleton
    abstract fun bindSecretCipher(impl: TinkSchoolRunSecretCipher): SchoolRunSecretCipher

    @Binds
    @Singleton
    abstract fun bindApiClient(impl: OkHttpSchoolRunApiClient): SchoolRunApiClient

    companion object {
        private const val SCHOOLRUN_SORT_ORDER = 4
        private const val HTTP_TIMEOUT_SECONDS = 25L
        private const val POOL_MAX_IDLE_CONNECTIONS = 4
        private const val POOL_KEEP_ALIVE_SECONDS = 25L

        @Provides
        @Singleton
        @SchoolRunHttpClient
        fun provideSchoolRunOkHttpClient(@RootHttpClient rootHttpClient: OkHttpClient): OkHttpClient =
            rootHttpClient.newBuilder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .connectionPool(
                    ConnectionPool(
                        maxIdleConnections = POOL_MAX_IDLE_CONNECTIONS,
                        keepAliveDuration = POOL_KEEP_ALIVE_SECONDS,
                        timeUnit = TimeUnit.SECONDS,
                    ),
                )
                .retryOnConnectionFailure(true)
                .connectTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()

        @Provides
        @Singleton
        fun provideSchoolRunDatabase(@ApplicationContext context: Context): SchoolRunDatabase = Room.databaseBuilder(
            context = context,
            klass = SchoolRunDatabase::class.java,
            name = SchoolRunDatabase.DATABASE_NAME,
        ).build()

        @Provides
        fun provideAccountDao(db: SchoolRunDatabase): SchoolRunAccountDao = db.accountDao()

        @Provides
        fun provideLedgerDao(db: SchoolRunDatabase): SchoolRunLedgerDao = db.ledgerDao()

        @Provides
        @IntoSet
        fun provideSchoolRunToolDescriptor(): ToolDescriptor = ToolDescriptor(
            id = SCHOOLRUN_TOOL_ID,
            titleRes = R.string.schoolrun_tool_title,
            descriptionRes = R.string.schoolrun_tool_description,
            category = ToolCategory.ACADEMIC,
            requiredTier = LicenseTier.STANDARD,
            scopeId = SCHOOLRUN_TOOL_ID,
            entryKey = SchoolRunNavKey.Home,
            searchKeywords = listOf(
                "模拟校园跑",
                "校园跑",
                "阳光跑",
                "跑步",
                "体测",
                "打卡点",
                "schoolrun",
                "sunshinerun",
                "xiaoyuanpao",
                "yangguangpao",
            ),
            iconKey = ToolIconKey.CAMPUS_RUN,
            isPinnedByDefault = false,
            sortOrder = SCHOOLRUN_SORT_ORDER,
        )

        @Provides
        @IntoSet
        fun provideSchoolRunEntryInstaller(): EntryProviderInstaller = {
            installSchoolRunEntries()
        }
    }
}
