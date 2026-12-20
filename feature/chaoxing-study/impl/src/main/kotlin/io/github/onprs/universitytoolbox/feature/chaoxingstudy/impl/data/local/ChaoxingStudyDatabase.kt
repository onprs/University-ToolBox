package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 学习通课程学习与 AI 题库自治 Room 数据库，独立导出 Schema 至 `feature/chaoxing-study/impl/schemas`。
 */
@Database(
    entities = [
        StudyPlanEntity::class,
        StudyCourseSnapshotEntity::class,
        StudyTaskEntity::class,
        StudyCardLayoutCacheEntity::class,
        StudyWorkDraftEntity::class,
        StudyRunLogEntity::class,
        StudyPreferenceEntity::class,
        TikuModelEntity::class,
        TikuRequestEntity::class,
        TikuCacheEntryEntity::class,
        TikuCacheAudioLinkEntity::class,
        TikuAudioTranscriptionEntity::class,
        TikuModelCallEntity::class,
        TikuQueryFactEntity::class,
        TikuModelTestEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class ChaoxingStudyDatabase : RoomDatabase() {
    abstract fun planDao(): StudyPlanDao

    abstract fun snapshotDao(): StudySnapshotDao

    abstract fun taskDao(): StudyTaskDao

    abstract fun cardCacheDao(): StudyCardCacheDao

    abstract fun workDraftDao(): StudyWorkDraftDao

    abstract fun runLogDao(): StudyRunLogDao

    abstract fun preferenceDao(): StudyPreferenceDao

    abstract fun tikuModelDao(): TikuModelDao

    abstract fun tikuCacheDao(): TikuCacheDao

    abstract fun tikuAuditDao(): TikuAuditDao

    companion object {
        const val DATABASE_NAME = "chaoxing_study.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `study_course_snapshots` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "ALTER TABLE `study_course_snapshots` ADD COLUMN `progressSyncedAtMs` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    """
                    UPDATE `study_course_snapshots`
                    SET `progressSyncedAtMs` = `syncedAtMs`
                    WHERE `totalTaskPoints` > 0
                       OR `platformModifiedAt` > 0
                       OR (`chaptersJson` != '' AND `chaptersJson` != '[]')
                    """.trimIndent(),
                )
            }
        }
    }
}
