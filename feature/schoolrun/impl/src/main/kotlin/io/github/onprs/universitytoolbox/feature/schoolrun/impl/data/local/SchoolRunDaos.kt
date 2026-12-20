package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * 模拟校园跑账号持久层 DAO。
 */
@Dao
interface SchoolRunAccountDao {
    @Query("SELECT * FROM schoolrun_accounts ORDER BY isSelected DESC, lastLoginAtEpochMs DESC")
    fun observeAll(): Flow<List<SchoolRunAccountEntity>>

    @Query("SELECT * FROM schoolrun_accounts ORDER BY isSelected DESC, lastLoginAtEpochMs DESC")
    suspend fun getAll(): List<SchoolRunAccountEntity>

    @Query("SELECT * FROM schoolrun_accounts WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): SchoolRunAccountEntity?

    @Query("SELECT * FROM schoolrun_accounts WHERE isSelected = 1 LIMIT 1")
    suspend fun findSelected(): SchoolRunAccountEntity?

    @Query("SELECT COUNT(*) FROM schoolrun_accounts")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: SchoolRunAccountEntity)

    @Query("UPDATE schoolrun_accounts SET isSelected = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun selectOnly(id: String)

    @Transaction
    suspend fun upsertAndSelect(account: SchoolRunAccountEntity) {
        upsert(account)
        selectOnly(account.id)
    }

    @Query(
        "UPDATE schoolrun_accounts SET encryptedCampusToken = :campusToken, " +
            "encryptedWhfToken = :whfToken, peOnly = :peOnly, displayName = :displayName, " +
            "lastLoginAtEpochMs = :loginAtEpochMs WHERE id = :id",
    )
    suspend fun updateSessionTokens(
        id: String,
        campusToken: String,
        whfToken: String?,
        peOnly: Boolean,
        displayName: String,
        loginAtEpochMs: Long,
    )

    @Query("DELETE FROM schoolrun_accounts WHERE id = :id")
    suspend fun deleteById(id: String)
}

/**
 * 模拟校园跑本地操作账本 DAO，按 `accountId` 物理隔离查询与操作。
 */
@Dao
interface SchoolRunLedgerDao {
    @Query("SELECT * FROM schoolrun_ledger_batches WHERE accountId = :accountId ORDER BY createdAtEpochMs DESC")
    fun observeByAccount(accountId: String): Flow<List<SchoolRunLedgerBatchEntity>>

    @Query("SELECT * FROM schoolrun_ledger_batches WHERE accountId = :accountId ORDER BY createdAtEpochMs DESC")
    suspend fun getByAccount(accountId: String): List<SchoolRunLedgerBatchEntity>

    @Query("SELECT * FROM schoolrun_ledger_batches WHERE accountId = :accountId AND batchId = :batchId LIMIT 1")
    suspend fun findBatch(accountId: String, batchId: String): SchoolRunLedgerBatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(batch: SchoolRunLedgerBatchEntity)

    @Query("DELETE FROM schoolrun_ledger_batches WHERE accountId = :accountId AND batchId = :batchId")
    suspend fun deleteBatch(accountId: String, batchId: String)

    @Query("DELETE FROM schoolrun_ledger_batches WHERE accountId = :accountId")
    suspend fun deleteAllForAccount(accountId: String)
}
