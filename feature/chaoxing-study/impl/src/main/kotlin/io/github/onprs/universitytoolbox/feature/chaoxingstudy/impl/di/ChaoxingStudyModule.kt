package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.di

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.tool.api.EntryProviderInstaller
import io.github.onprs.universitytoolbox.core.tool.api.ToolCategory
import io.github.onprs.universitytoolbox.core.tool.api.ToolDescriptor
import io.github.onprs.universitytoolbox.core.tool.api.ToolIconKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.CHAOXING_STUDY_TOOL_ID
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.api.ChaoxingStudyNavKey
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.RoomNativeHostCache
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCardCacheDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferenceDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRunLogDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudySnapshotDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyWorkDraftDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuAuditDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelDao
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TinkTikuSecretCipher
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyForegroundServiceController
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.service.AndroidStudyForegroundServiceController
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.installChaoxingStudyEntries
import javax.inject.Singleton

/**
 * 学习通课程学习与 AI 题库模块 Hilt 依赖装配与工具自注册模块。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ChaoxingStudyModule {
    @Binds
    @Singleton
    abstract fun bindTikuSecretCipher(impl: TinkTikuSecretCipher): TikuSecretCipher

    @Binds
    @Singleton
    abstract fun bindNativeHostCache(impl: RoomNativeHostCache): NativeHostCache

    @Binds
    @Singleton
    abstract fun bindForegroundServiceController(
        impl: AndroidStudyForegroundServiceController,
    ): StudyForegroundServiceController

    companion object {
        @Provides
        @Singleton
        fun provideChaoxingStudyDatabase(@ApplicationContext context: Context): ChaoxingStudyDatabase =
            Room.databaseBuilder(
                context = context,
                klass = ChaoxingStudyDatabase::class.java,
                name = ChaoxingStudyDatabase.DATABASE_NAME,
            ).addMigrations(ChaoxingStudyDatabase.MIGRATION_1_2).build()

        @Provides
        fun providePlanDao(db: ChaoxingStudyDatabase): StudyPlanDao = db.planDao()

        @Provides
        fun provideSnapshotDao(db: ChaoxingStudyDatabase): StudySnapshotDao = db.snapshotDao()

        @Provides
        fun provideTaskDao(db: ChaoxingStudyDatabase): StudyTaskDao = db.taskDao()

        @Provides
        fun provideCardCacheDao(db: ChaoxingStudyDatabase): StudyCardCacheDao = db.cardCacheDao()

        @Provides
        fun provideWorkDraftDao(db: ChaoxingStudyDatabase): StudyWorkDraftDao = db.workDraftDao()

        @Provides
        fun provideRunLogDao(db: ChaoxingStudyDatabase): StudyRunLogDao = db.runLogDao()

        @Provides
        fun providePreferenceDao(db: ChaoxingStudyDatabase): StudyPreferenceDao = db.preferenceDao()

        @Provides
        fun provideTikuModelDao(db: ChaoxingStudyDatabase): TikuModelDao = db.tikuModelDao()

        @Provides
        fun provideTikuCacheDao(db: ChaoxingStudyDatabase): TikuCacheDao = db.tikuCacheDao()

        @Provides
        fun provideTikuAuditDao(db: ChaoxingStudyDatabase): TikuAuditDao = db.tikuAuditDao()

        @Provides
        @IntoSet
        fun provideChaoxingStudyToolDescriptor(): ToolDescriptor = ToolDescriptor(
            id = CHAOXING_STUDY_TOOL_ID,
            titleRes = R.string.chaoxing_study_tool_title,
            descriptionRes = R.string.chaoxing_study_tool_description,
            category = ToolCategory.ACADEMIC,
            requiredTier = LicenseTier.PRO,
            scopeId = CHAOXING_STUDY_TOOL_ID,
            entryKey = ChaoxingStudyNavKey.StudyHub,
            searchKeywords = listOf(
                "学习通",
                "刷课",
                "网课",
                "课程学习",
                "题库",
                "测验",
                "自动答题",
                "chaoxing",
                "study",
                "tiku",
            ),
            iconKey = ToolIconKey.COURSE_STUDY,
            isPinnedByDefault = false,
            sortOrder = 2,
        )

        @Provides
        @IntoSet
        fun provideChaoxingStudyEntryInstaller(): EntryProviderInstaller = {
            installChaoxingStudyEntries()
        }
    }
}
