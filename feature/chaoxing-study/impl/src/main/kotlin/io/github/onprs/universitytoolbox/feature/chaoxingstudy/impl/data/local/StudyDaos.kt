package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface StudyPlanDao {
    @Query("SELECT * FROM study_plans ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<StudyPlanEntity>>

    @Query("SELECT * FROM study_plans WHERE accountId = :accountId ORDER BY updatedAtMs DESC")
    fun observeByAccount(accountId: String): Flow<List<StudyPlanEntity>>

    @Query("SELECT * FROM study_plans WHERE planId = :planId LIMIT 1")
    fun observeById(planId: String): Flow<StudyPlanEntity?>

    @Query("SELECT * FROM study_plans WHERE planId = :planId LIMIT 1")
    suspend fun getById(planId: String): StudyPlanEntity?

    @Query("SELECT * FROM study_plans WHERE status = :status")
    suspend fun getByStatus(status: String): List<StudyPlanEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plan: StudyPlanEntity)

    @Query(
        "UPDATE study_plans SET status = :status, completedTasks = :completedTasks, " +
            "lastMessage = :lastMessage, updatedAtMs = :updatedAtMs WHERE planId = :planId",
    )
    suspend fun updateProgress(
        planId: String,
        status: String,
        completedTasks: Int,
        lastMessage: String,
        updatedAtMs: Long,
    )

    @Query("DELETE FROM study_plans WHERE planId = :planId")
    suspend fun deleteById(planId: String)
}

@Dao
interface StudySnapshotDao {
    @Query(
        "SELECT * FROM study_course_snapshots WHERE accountId = :accountId " +
            "ORDER BY " +
            "CASE " +
            "WHEN platformState = 'closed' THEN 4 " +
            "WHEN totalTaskPoints > 0 AND passedTaskPoints < totalTaskPoints THEN 0 " +
            "WHEN totalTaskPoints > 0 AND passedTaskPoints >= totalTaskPoints THEN 2 " +
            "WHEN progressSyncedAtMs > 0 OR platformModifiedAt > 0 " +
            "OR (chaptersJson != '' AND chaptersJson != '[]') THEN 3 " +
            "ELSE 1 " +
            "END ASC, " +
            "sortOrder ASC, CAST(courseId AS INTEGER) DESC, title ASC, courseId ASC, clazzId ASC",
    )
    fun observeByAccount(accountId: String): Flow<List<StudyCourseSnapshotEntity>>

    @Query(
        "SELECT * FROM study_course_snapshots WHERE accountId = :accountId " +
            "ORDER BY " +
            "CASE " +
            "WHEN platformState = 'closed' THEN 4 " +
            "WHEN totalTaskPoints > 0 AND passedTaskPoints < totalTaskPoints THEN 0 " +
            "WHEN totalTaskPoints > 0 AND passedTaskPoints >= totalTaskPoints THEN 2 " +
            "WHEN progressSyncedAtMs > 0 OR platformModifiedAt > 0 " +
            "OR (chaptersJson != '' AND chaptersJson != '[]') THEN 3 " +
            "ELSE 1 " +
            "END ASC, " +
            "sortOrder ASC, CAST(courseId AS INTEGER) DESC, title ASC, courseId ASC, clazzId ASC",
    )
    suspend fun getByAccount(accountId: String): List<StudyCourseSnapshotEntity>

    @Query(
        "SELECT * FROM study_course_snapshots " +
            "WHERE accountId = :accountId AND courseId = :courseId AND clazzId = :clazzId LIMIT 1",
    )
    fun observeCourse(accountId: String, courseId: String, clazzId: String): Flow<StudyCourseSnapshotEntity?>

    @Query(
        "SELECT * FROM study_course_snapshots " +
            "WHERE accountId = :accountId AND courseId = :courseId AND clazzId = :clazzId LIMIT 1",
    )
    suspend fun getCourse(accountId: String, courseId: String, clazzId: String): StudyCourseSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snapshot: StudyCourseSnapshotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(snapshots: List<StudyCourseSnapshotEntity>)

    @Query("DELETE FROM study_course_snapshots WHERE accountId = :accountId")
    suspend fun deleteByAccount(accountId: String)

    @Transaction
    suspend fun replaceForAccount(accountId: String, snapshots: List<StudyCourseSnapshotEntity>) {
        deleteByAccount(accountId)
        if (snapshots.isNotEmpty()) {
            upsertAll(snapshots)
        }
    }
}

@Dao
interface StudyTaskDao {
    @Query("SELECT * FROM study_tasks WHERE planId = :planId ORDER BY sortOrder ASC")
    fun observeByPlan(planId: String): Flow<List<StudyTaskEntity>>

    @Query("SELECT * FROM study_tasks WHERE planId = :planId ORDER BY sortOrder ASC")
    suspend fun getByPlan(planId: String): List<StudyTaskEntity>

    @Query("SELECT * FROM study_tasks WHERE taskId = :taskId LIMIT 1")
    fun observeById(taskId: String): Flow<StudyTaskEntity?>

    @Query("SELECT * FROM study_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): StudyTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tasks: List<StudyTaskEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: StudyTaskEntity)

    @Query(
        "UPDATE study_tasks SET status = :targetStatus, updatedAtMs = :nowMs " +
            "WHERE status IN (:sourceStatuses)",
    )
    suspend fun transitionStatuses(sourceStatuses: List<String>, targetStatus: String, nowMs: Long)

    @Query(
        "UPDATE study_tasks SET status = :status, playedSec = :playedSec, " +
            "mediaPlanJson = :mediaPlanJson, failureClass = :failureClass, failureDetail = :failureDetail, " +
            "updatedAtMs = :updatedAtMs WHERE taskId = :taskId",
    )
    suspend fun updateExecutionState(
        taskId: String,
        status: String,
        playedSec: Int,
        mediaPlanJson: String?,
        failureClass: String,
        failureDetail: String,
        updatedAtMs: Long,
    )

    @Query("DELETE FROM study_tasks WHERE planId = :planId")
    suspend fun deleteByPlan(planId: String)
}

@Dao
interface StudyCardCacheDao {
    @Query("SELECT * FROM study_card_layout_cache WHERE cacheKey = :key LIMIT 1")
    fun getBlocking(key: String): StudyCardLayoutCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertBlocking(entity: StudyCardLayoutCacheEntity)

    @Query("DELETE FROM study_card_layout_cache WHERE expiresAtMs <= :nowMs")
    suspend fun pruneExpired(nowMs: Long)
}

@Dao
interface StudyWorkDraftDao {
    @Query("SELECT * FROM study_work_drafts WHERE taskId = :taskId ORDER BY sortOrder ASC")
    fun observeByTask(taskId: String): Flow<List<StudyWorkDraftEntity>>

    @Query("SELECT * FROM study_work_drafts WHERE taskId = :taskId ORDER BY sortOrder ASC")
    suspend fun getByTask(taskId: String): List<StudyWorkDraftEntity>

    @Query("SELECT * FROM study_work_drafts WHERE draftId = :draftId LIMIT 1")
    suspend fun getById(draftId: String): StudyWorkDraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(drafts: List<StudyWorkDraftEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: StudyWorkDraftEntity)

    @Query("DELETE FROM study_work_drafts WHERE taskId = :taskId")
    suspend fun deleteByTask(taskId: String)
}

@Dao
interface StudyRunLogDao {
    @Query("SELECT * FROM study_run_logs WHERE planId = :planId ORDER BY id DESC LIMIT :limit")
    fun observeRecentByPlan(planId: String, limit: Int = 100): Flow<List<StudyRunLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: StudyRunLogEntity)

    @Query("DELETE FROM study_run_logs WHERE id NOT IN (SELECT id FROM study_run_logs ORDER BY id DESC LIMIT :keep)")
    suspend fun trimToLatest(keep: Int = 500)
}

@Dao
interface StudyPreferenceDao {
    @Query("SELECT * FROM study_preferences")
    fun observeAll(): Flow<List<StudyPreferenceEntity>>

    @Query("SELECT value FROM study_preferences WHERE `key` = :key LIMIT 1")
    suspend fun getValue(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entity: StudyPreferenceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putAll(entities: List<StudyPreferenceEntity>)
}

@Dao
interface TikuModelDao {
    @Query("SELECT * FROM tiku_models ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<TikuModelEntity>>

    @Query("SELECT * FROM tiku_models ORDER BY updatedAtMs DESC")
    suspend fun getAll(): List<TikuModelEntity>

    @Query("SELECT * FROM tiku_models WHERE modelId = :modelId LIMIT 1")
    suspend fun getById(modelId: String): TikuModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TikuModelEntity)

    @Query("UPDATE tiku_models SET slotRole = :noneRole WHERE slotRole = :targetRole")
    suspend fun clearSlotRole(targetRole: String, noneRole: String = TikuSlotRole.NONE)

    @Query("UPDATE tiku_models SET slotRole = :role, updatedAtMs = :updatedAtMs WHERE modelId = :modelId")
    suspend fun assignSlotRole(modelId: String, role: String, updatedAtMs: Long)

    @Transaction
    suspend fun setUniqueSlotRole(modelId: String, role: String, updatedAtMs: Long) {
        if (role != TikuSlotRole.NONE) {
            clearSlotRole(targetRole = role)
        }
        assignSlotRole(modelId = modelId, role = role, updatedAtMs = updatedAtMs)
    }

    @Query("DELETE FROM tiku_models WHERE modelId = :modelId")
    suspend fun deleteById(modelId: String)
}

@Dao
interface TikuCacheDao {
    @Query(
        "SELECT * FROM tiku_cache_entries WHERE invalidatedAtMs IS NULL " +
            "ORDER BY createdAtMs DESC LIMIT :limit",
    )
    fun observeActiveEntries(limit: Int = 200): Flow<List<TikuCacheEntryEntity>>

    @Query(
        "SELECT * FROM tiku_cache_entries WHERE cacheKey = :cacheKey " +
            "AND invalidatedAtMs IS NULL AND expiresAtMs > :nowMs ORDER BY createdAtMs DESC LIMIT 1",
    )
    suspend fun findActiveExact(cacheKey: String, nowMs: Long): TikuCacheEntryEntity?

    @Query("SELECT * FROM tiku_cache_entries WHERE id = :entryId LIMIT 1")
    suspend fun getById(entryId: String): TikuCacheEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCacheEntry(entry: TikuCacheEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudioLinks(links: List<TikuCacheAudioLinkEntity>)

    @Query("SELECT * FROM tiku_cache_audio_links WHERE cacheEntryId = :entryId")
    suspend fun getAudioLinks(entryId: String): List<TikuCacheAudioLinkEntity>

    @Query(
        "UPDATE tiku_cache_entries SET invalidatedAtMs = :nowMs, invalidationReason = :reason " +
            "WHERE id = :entryId AND invalidatedAtMs IS NULL",
    )
    suspend fun softInvalidateCacheEntry(entryId: String, nowMs: Long, reason: String)

    @Query(
        "UPDATE tiku_audio_transcriptions SET invalidatedAtMs = :nowMs " +
            "WHERE scope = :scope AND scopeKeyHash = :scopeKeyHash " +
            "AND audioDigest = :audioDigest AND invalidatedAtMs IS NULL",
    )
    suspend fun softInvalidateAudioTranscription(scope: String, scopeKeyHash: String, audioDigest: String, nowMs: Long)

    @Query(
        "SELECT * FROM tiku_audio_transcriptions WHERE cacheKey = :cacheKey " +
            "AND invalidatedAtMs IS NULL AND expiresAtMs > :nowMs ORDER BY createdAtMs DESC LIMIT 1",
    )
    suspend fun findActiveAudioTranscription(cacheKey: String, nowMs: Long): TikuAudioTranscriptionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAudioTranscription(entry: TikuAudioTranscriptionEntity)

    @Query(
        "UPDATE tiku_cache_entries SET invalidatedAtMs = :nowMs, invalidationReason = 'expired' " +
            "WHERE invalidatedAtMs IS NULL AND expiresAtMs <= :nowMs",
    )
    suspend fun purgeExpiredCache(nowMs: Long)

    @Transaction
    suspend fun saveExactCacheWithAudioLinks(entry: TikuCacheEntryEntity, links: List<TikuCacheAudioLinkEntity>) {
        insertCacheEntry(entry)
        if (links.isNotEmpty()) {
            insertAudioLinks(links)
        }
    }

    /** 严格对齐 ByebyeOCS-Tiku：失效精确缓存条目时在同一事务内联动失效关联音频转写缓存。 */
    @Transaction
    suspend fun invalidateExactAndLinkedAudio(entryId: String, nowMs: Long, reason: String): Boolean {
        val existing = getById(entryId) ?: return false
        if (existing.invalidatedAtMs != null) return false
        softInvalidateCacheEntry(entryId, nowMs, reason)
        val links = getAudioLinks(entryId)
        for (link in links) {
            softInvalidateAudioTranscription(
                scope = link.scope,
                scopeKeyHash = link.scopeKeyHash,
                audioDigest = link.audioDigest,
                nowMs = nowMs,
            )
        }
        return true
    }
}

@Dao
interface TikuAuditDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRequest(record: TikuRequestEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModelCalls(calls: List<TikuModelCallEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertQueryFact(fact: TikuQueryFactEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertModelTest(test: TikuModelTestEntity)

    @Query("SELECT * FROM tiku_query_facts ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentFacts(limit: Int = 200): Flow<List<TikuQueryFactEntity>>

    @Query("SELECT * FROM tiku_model_calls ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentCalls(limit: Int = 500): Flow<List<TikuModelCallEntity>>
}
