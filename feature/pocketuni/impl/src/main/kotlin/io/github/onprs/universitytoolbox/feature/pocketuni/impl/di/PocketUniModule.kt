package io.github.onprs.universitytoolbox.feature.pocketuni.impl.di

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
import io.github.onprs.universitytoolbox.core.tool.api.EntryProviderInstaller
import io.github.onprs.universitytoolbox.core.tool.api.ToolCategory
import io.github.onprs.universitytoolbox.core.tool.api.ToolDescriptor
import io.github.onprs.universitytoolbox.core.tool.api.ToolIconKey
import io.github.onprs.universitytoolbox.feature.pocketuni.api.POCKETUNI_TOOL_ID
import io.github.onprs.universitytoolbox.feature.pocketuni.api.PocketUniNavKey
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniDatabase
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabEventDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniGrabTaskDao
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.TinkPocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.service.AndroidPocketUniGrabForegroundServiceController
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.installPocketUniEntries
import javax.inject.Singleton

/**
 * 第二课堂（PocketUni）助手模块 Hilt 依赖装配与工具自注册模块。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PocketUniModule {
    @Binds
    @Singleton
    abstract fun bindSecretCipher(impl: TinkPocketUniSecretCipher): PocketUniSecretCipher

    @Binds
    @Singleton
    abstract fun bindForegroundServiceController(
        impl: AndroidPocketUniGrabForegroundServiceController,
    ): PocketUniGrabForegroundServiceController

    companion object {
        private const val POCKETUNI_SORT_ORDER = 3

        @Provides
        @Singleton
        fun providePocketUniDatabase(@ApplicationContext context: Context): PocketUniDatabase = Room.databaseBuilder(
            context = context,
            klass = PocketUniDatabase::class.java,
            name = PocketUniDatabase.DATABASE_NAME,
        ).build()

        @Provides
        fun provideAccountDao(db: PocketUniDatabase): PocketUniAccountDao = db.accountDao()

        @Provides
        fun provideGrabTaskDao(db: PocketUniDatabase): PocketUniGrabTaskDao = db.grabTaskDao()

        @Provides
        fun provideGrabEventDao(db: PocketUniDatabase): PocketUniGrabEventDao = db.grabEventDao()

        @Provides
        @IntoSet
        fun providePocketUniToolDescriptor(): ToolDescriptor = ToolDescriptor(
            id = POCKETUNI_TOOL_ID,
            titleRes = R.string.pocketuni_tool_title,
            descriptionRes = R.string.pocketuni_tool_description,
            category = ToolCategory.ACADEMIC,
            requiredTier = LicenseTier.STANDARD,
            scopeId = POCKETUNI_TOOL_ID,
            entryKey = PocketUniNavKey.Home,
            searchKeywords = listOf(
                "第二课堂",
                "口袋校园",
                "二课",
                "抢活动",
                "活动报名",
                "二课学分",
                "学分",
                "pocketuni",
                "pu",
                "dierketang",
                "koudaixiaoyuan",
            ),
            iconKey = ToolIconKey.CAMPUS_ACTIVITY,
            isPinnedByDefault = false,
            sortOrder = POCKETUNI_SORT_ORDER,
        )

        @Provides
        @IntoSet
        fun providePocketUniEntryInstaller(): EntryProviderInstaller = {
            installPocketUniEntries()
        }
    }
}
