package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PocketUniAccountDao {
    @Query("SELECT * FROM pocketuni_accounts ORDER BY is_selected DESC, updated_at_ms DESC")
    fun observeAll(): Flow<List<PocketUniAccountEntity>>

    @Query("SELECT * FROM pocketuni_accounts ORDER BY is_selected DESC, updated_at_ms DESC")
    suspend fun getAll(): List<PocketUniAccountEntity>

    @Query("SELECT * FROM pocketuni_accounts WHERE id = :accountId LIMIT 1")
    suspend fun getById(accountId: String): PocketUniAccountEntity?

    @Query("SELECT * FROM pocketuni_accounts WHERE school_id = :schoolId AND username = :username LIMIT 1")
    suspend fun getBySchoolAndUsername(schoolId: Long, username: String): PocketUniAccountEntity?

    @Query("SELECT COUNT(*) FROM pocketuni_accounts")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: PocketUniAccountEntity)

    @Query("UPDATE pocketuni_accounts SET is_selected = CASE WHEN id = :accountId THEN 1 ELSE 0 END")
    suspend fun selectOnly(accountId: String)

    @Query(
        "UPDATE pocketuni_accounts SET encrypted_token = :encryptedToken, token_deadline = :deadline, " +
            "device = :device, updated_at_ms = :updatedAtMs WHERE id = :accountId",
    )
    suspend fun updateToken(
        accountId: String,
        encryptedToken: String,
        deadline: Long,
        updatedAtMs: Long,
        device: String = "pc",
    )

    @Query(
        "UPDATE pocketuni_accounts SET clock_offset_ms = :offsetMs, updated_at_ms = :updatedAtMs " +
            "WHERE id = :accountId",
    )
    suspend fun updateClockOffset(accountId: String, offsetMs: Long, updatedAtMs: Long)

    @Query("DELETE FROM pocketuni_accounts WHERE id = :accountId")
    suspend fun deleteById(accountId: String)

    @Transaction
    suspend fun upsertAndSelect(account: PocketUniAccountEntity) {
        upsert(account)
        selectOnly(account.id)
    }
}

@Dao
interface PocketUniGrabTaskDao {
    @Query("SELECT * FROM pocketuni_grab_tasks ORDER BY created_at_ms DESC")
    fun observeAll(): Flow<List<PocketUniGrabTaskEntity>>

    @Query("SELECT * FROM pocketuni_grab_tasks WHERE account_id = :accountId ORDER BY created_at_ms DESC")
    fun observeByAccount(accountId: String): Flow<List<PocketUniGrabTaskEntity>>

    @Query("SELECT * FROM pocketuni_grab_tasks WHERE status = 'RUNNING' ORDER BY created_at_ms DESC")
    suspend fun getRunning(): List<PocketUniGrabTaskEntity>

    @Query("SELECT * FROM pocketuni_grab_tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: String): PocketUniGrabTaskEntity?

    @Query("SELECT * FROM pocketuni_grab_tasks WHERE account_id = :accountId AND job_id = :jobId LIMIT 1")
    suspend fun getByAccountAndJobId(accountId: String, jobId: String): PocketUniGrabTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: PocketUniGrabTaskEntity)

    @Query("DELETE FROM pocketuni_grab_tasks WHERE id = :taskId")
    suspend fun deleteById(taskId: String)

    @Query("DELETE FROM pocketuni_grab_tasks WHERE account_id = :accountId")
    suspend fun deleteByAccount(accountId: String)

    @Query("DELETE FROM pocketuni_grab_tasks WHERE status != 'RUNNING'")
    suspend fun deleteFinished()
}

@Dao
interface PocketUniGrabEventDao {
    @Query("SELECT * FROM pocketuni_grab_events WHERE task_id = :taskId ORDER BY seq DESC LIMIT :limit")
    fun observeByTask(taskId: String, limit: Int = DEFAULT_LIMIT): Flow<List<PocketUniGrabEventEntity>>

    @Query("SELECT * FROM pocketuni_grab_events ORDER BY id DESC LIMIT :limit")
    fun observeRecent(limit: Int = DEFAULT_LIMIT): Flow<List<PocketUniGrabEventEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: PocketUniGrabEventEntity): Long

    @Query("DELETE FROM pocketuni_grab_events WHERE task_id = :taskId")
    suspend fun deleteByTask(taskId: String)

    @Query(
        "DELETE FROM pocketuni_grab_events WHERE task_id NOT IN (SELECT id FROM pocketuni_grab_tasks)",
    )
    suspend fun pruneOrphans()

    companion object {
        const val DEFAULT_LIMIT = 120
    }
}
