package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * 第二课堂模块自治 Room 数据库（已纳入云备份排除列表）。
 */
@Database(
    entities = [
        PocketUniAccountEntity::class,
        PocketUniGrabTaskEntity::class,
        PocketUniGrabEventEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PocketUniDatabase : RoomDatabase() {
    abstract fun accountDao(): PocketUniAccountDao

    abstract fun grabTaskDao(): PocketUniGrabTaskDao

    abstract fun grabEventDao(): PocketUniGrabEventDao

    companion object {
        const val DATABASE_NAME = "pocketuni_autonomous.db"
    }
}
