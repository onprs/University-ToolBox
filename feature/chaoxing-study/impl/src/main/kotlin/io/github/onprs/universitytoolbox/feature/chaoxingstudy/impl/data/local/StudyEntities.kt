package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object StudyPlanStatus {
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val COMPLETED = "COMPLETED"
    const val STOPPED = "STOPPED"
    const val ATTENTION_REQUIRED = "ATTENTION_REQUIRED"
}

object StudyTaskStatus {
    const val PENDING = "PENDING"
    const val RUNNING = "RUNNING"
    const val PAUSED = "PAUSED"
    const val WAITING_REVIEW = "WAITING_REVIEW"
    const val VERIFYING = "VERIFYING"
    const val COMPLETED = "COMPLETED"
    const val NEEDS_VERIFICATION = "NEEDS_VERIFICATION"
    const val AUTH_EXPIRED = "AUTH_EXPIRED"
    const val SUBMISSION_UNKNOWN = "SUBMISSION_UNKNOWN"
    const val FAILED = "FAILED"
    const val SKIPPED = "SKIPPED"
}

object WorkSubmitMode {
    const val REVIEW = "REVIEW"
    const val AUTO = "AUTO"
}

object TikuSlotRole {
    const val NONE = "NONE"
    const val DEFAULT = "DEFAULT"
    const val CAPTION = "CAPTION"
    const val TRANSCRIBE = "TRANSCRIBE"
}

@Entity(tableName = "study_plans")
data class StudyPlanEntity(
    @PrimaryKey
    val planId: String,
    val accountId: String,
    val courseId: String,
    val clazzId: String,
    val cpi: String,
    val courseName: String,
    val enabledKindsCsv: String,
    val workSubmitMode: String,
    val status: String,
    val totalTasks: Int,
    val completedTasks: Int,
    val lastMessage: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "study_course_snapshots",
    primaryKeys = ["accountId", "courseId", "clazzId"],
)
data class StudyCourseSnapshotEntity(
    val accountId: String,
    val courseId: String,
    val clazzId: String,
    val cpi: String,
    val title: String,
    val teacher: String,
    val coverUrl: String,
    val platformState: String,
    val platformModifiedAt: Long,
    val chaptersJson: String,
    val totalTaskPoints: Int,
    val passedTaskPoints: Int,
    val syncedAtMs: Long,
    val sortOrder: Int = 0,
    val progressSyncedAtMs: Long = 0L,
)

@Entity(
    tableName = "study_tasks",
    indices = [
        Index(value = ["planId"]),
        Index(value = ["status"]),
    ],
)
data class StudyTaskEntity(
    @PrimaryKey
    val taskId: String,
    val planId: String,
    val accountId: String,
    val courseId: String,
    val clazzId: String,
    val cpi: String,
    val chapterId: String,
    val chapterTitle: String,
    val cardIndex: Int,
    val objectId: String,
    val jobId: String,
    val kind: String,
    val title: String,
    val status: String,
    val durationSec: Int,
    val playedSec: Int,
    val mediaPlanJson: String? = null,
    val workFingerprint: String? = null,
    val failureClass: String = "",
    val failureDetail: String = "",
    val verifiedAtMs: Long = 0L,
    val sortOrder: Int = 0,
    val updatedAtMs: Long = 0L,
)

@Entity(tableName = "study_card_layout_cache")
data class StudyCardLayoutCacheEntity(
    @PrimaryKey
    val cacheKey: String,
    val entryJson: String,
    val expiresAtMs: Long,
)

@Entity(
    tableName = "study_work_drafts",
    indices = [Index(value = ["taskId"])],
)
data class StudyWorkDraftEntity(
    @PrimaryKey
    val draftId: String,
    val taskId: String,
    val sheetFingerprint: String,
    val questionId: String,
    val questionType: String,
    val questionTitle: String,
    val questionJson: String,
    val rawAnswer: String,
    val mappedValuesJson: String,
    val answerSource: String,
    val cacheEntryId: String? = null,
    val totalTokens: Long = 0L,
    val usageComplete: Boolean = true,
    val errorDetail: String = "",
    val sortOrder: Int = 0,
    val updatedAtMs: Long = 0L,
)

@Entity(
    tableName = "study_run_logs",
    indices = [Index(value = ["planId"])],
)
data class StudyRunLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val planId: String,
    val taskId: String = "",
    val level: String,
    val category: String,
    val message: String,
    val timestampMs: Long,
)

@Entity(tableName = "study_preferences")
data class StudyPreferenceEntity(
    @PrimaryKey
    val key: String,
    val value: String,
)

@Entity(tableName = "tiku_models")
data class TikuModelEntity(
    @PrimaryKey
    val modelId: String,
    val displayName: String,
    val protocol: String,
    val vendor: String,
    val baseUrl: String,
    val upstreamModel: String,
    val encryptedApiKey: String?,
    val maskedApiKey: String,
    val vision: Boolean,
    val audio: Boolean,
    val toolCall: Boolean,
    val reasoning: Boolean,
    val contextLength: Int,
    val maxOutputTokens: Int,
    val allowLoopback: Boolean,
    val allowPrivateLan: Boolean,
    val disabled: Boolean,
    val slotRole: String,
    val updatedAtMs: Long,
)

@Entity(
    tableName = "tiku_requests",
    indices = [Index(value = ["requestId"], unique = true)],
)
data class TikuRequestEntity(
    @PrimaryKey
    val idempotencyKey: String,
    val requestId: String,
    val fingerprint: String,
    val state: String,
    val responseJson: String?,
    val errorCode: String,
    val createdAtMs: Long,
)

@Entity(
    tableName = "tiku_cache_entries",
    indices = [
        Index(value = ["cacheKey", "invalidatedAtMs"]),
    ],
)
data class TikuCacheEntryEntity(
    @PrimaryKey
    val id: String,
    val cacheKey: String,
    val offeringId: String,
    val promptVersion: String,
    val normVersion: String,
    val scope: String,
    val scopeKeyHash: String,
    val questionTitle: String,
    val questionOptions: String,
    val questionType: String,
    val imagesDigest: String,
    val audiosDigest: String,
    val answer: String,
    val sourceRequestId: String,
    val expiresAtMs: Long,
    val invalidatedAtMs: Long? = null,
    val invalidationReason: String = "",
    val createdAtMs: Long,
)

@Entity(
    tableName = "tiku_cache_audio_links",
    primaryKeys = ["cacheEntryId", "audioDigest"],
)
data class TikuCacheAudioLinkEntity(
    val cacheEntryId: String,
    val audioDigest: String,
    val scope: String,
    val scopeKeyHash: String,
)

@Entity(
    tableName = "tiku_audio_transcriptions",
    indices = [
        Index(value = ["cacheKey", "invalidatedAtMs"]),
        Index(value = ["scope", "scopeKeyHash", "audioDigest", "invalidatedAtMs"]),
    ],
)
data class TikuAudioTranscriptionEntity(
    @PrimaryKey
    val id: String,
    val cacheKey: String,
    val scope: String,
    val scopeKeyHash: String,
    val audioDigest: String,
    val modelId: String,
    val promptVersion: String,
    val transcript: String,
    val sourceRequestId: String,
    val expiresAtMs: Long,
    val invalidatedAtMs: Long? = null,
    val createdAtMs: Long,
)

@Entity(
    tableName = "tiku_model_calls",
    indices = [Index(value = ["requestId"])],
)
data class TikuModelCallEntity(
    @PrimaryKey
    val id: String,
    val requestId: String,
    val modelId: String,
    val slot: String,
    val status: String,
    val errorCode: String,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val totalTokens: Long?,
    val cacheReadTokens: Long?,
    val cacheWriteTokens: Long?,
    val usageComplete: Boolean,
    val latencyMs: Long,
    val createdAtMs: Long,
)

@Entity(tableName = "tiku_query_facts")
data class TikuQueryFactEntity(
    @PrimaryKey
    val requestId: String,
    val idempotencyKey: String,
    val offeringId: String,
    val mode: String,
    val cacheHit: Boolean,
    val status: String,
    val errorCode: String,
    val totalTokens: Long,
    val usageComplete: Boolean,
    val latencyMs: Long,
    val createdAtMs: Long,
)

@Entity(
    tableName = "tiku_model_tests",
    indices = [Index(value = ["modelId"])],
)
data class TikuModelTestEntity(
    @PrimaryKey
    val id: String,
    val modelId: String,
    val kind: String,
    val ok: Boolean,
    val errorCode: String,
    val latencyMs: Long,
    val createdAtMs: Long,
)
