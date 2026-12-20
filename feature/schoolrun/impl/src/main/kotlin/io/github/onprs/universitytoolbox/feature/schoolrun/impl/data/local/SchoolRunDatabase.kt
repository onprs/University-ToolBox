package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * 模拟校园跑模块自治 Room 数据库（已纳入云备份与设备迁移排除列表）。
 */
@Database(
    entities = [
        SchoolRunAccountEntity::class,
        SchoolRunLedgerBatchEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class SchoolRunDatabase : RoomDatabase() {
    abstract fun accountDao(): SchoolRunAccountDao

    abstract fun ledgerDao(): SchoolRunLedgerDao

    companion object {
        const val DATABASE_NAME = "schoolrun_autonomous.db"
    }
}
