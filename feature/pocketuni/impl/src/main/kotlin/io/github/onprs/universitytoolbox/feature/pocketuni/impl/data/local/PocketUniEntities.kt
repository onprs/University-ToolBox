package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 本地保存的第二课堂账号实体；密码与会话令牌均经 Tink AEAD 密文落库。
 */
@Entity(
    tableName = "pocketuni_accounts",
    indices = [Index(value = ["school_id", "username"], unique = true)],
)
data class PocketUniAccountEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "school_id")
    val schoolId: Long,
    @ColumnInfo(name = "school_name")
    val schoolName: String,
    val username: String,
    @ColumnInfo(name = "real_name")
    val realName: String,
    @ColumnInfo(name = "college_name")
    val collegeName: String,
    val major: String,
    @ColumnInfo(name = "class_name")
    val className: String,
    @ColumnInfo(name = "avatar_url")
    val avatarUrl: String,
    val device: String,
    @ColumnInfo(name = "encrypted_password")
    val encryptedPassword: String,
    @ColumnInfo(name = "encrypted_token")
    val encryptedToken: String,
    @ColumnInfo(name = "token_deadline")
    val tokenDeadline: Long,
    @ColumnInfo(name = "clock_offset_ms")
    val clockOffsetMs: Long,
    @ColumnInfo(name = "is_selected")
    val isSelected: Boolean,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,
)

/**
 * 自动抢活动任务状态常量。
 */
object PocketUniGrabTaskStatus {
    const val RUNNING = "RUNNING"
    const val COMPLETED = "COMPLETED"
    const val CANCELLED = "CANCELLED"
    const val FAILED = "FAILED"
}

/**
 * 自动抢活动任务持久化实体，记录运行配置、统计摘要与实时终态。
 */
@Entity(
    tableName = "pocketuni_grab_tasks",
    indices = [Index(value = ["account_id"]), Index(value = ["status"])],
)
data class PocketUniGrabTaskEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "job_id")
    val jobId: String,
    val title: String,
    @ColumnInfo(name = "params_json")
    val paramsJson: String,
    @ColumnInfo(name = "dry_run")
    val dryRun: Boolean,
    val status: String,
    val discovered: Int = 0,
    val scheduled: Int = 0,
    val joined: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val attempts: Int = 0,
    @ColumnInfo(name = "last_seq")
    val lastSeq: Long = 0L,
    @ColumnInfo(name = "last_message")
    val lastMessage: String = "",
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms")
    val updatedAtMs: Long,
)

/**
 * 自动抢活动任务实时事件流水实体。
 */
@Entity(
    tableName = "pocketuni_grab_events",
    indices = [Index(value = ["task_id", "seq"], unique = true)],
)
data class PocketUniGrabEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "task_id")
    val taskId: String,
    val seq: Long,
    @ColumnInfo(name = "event_type")
    val eventType: String,
    @ColumnInfo(name = "activity_id")
    val activityId: Long,
    @ColumnInfo(name = "activity_name")
    val activityName: String,
    val message: String,
    val error: String,
    @ColumnInfo(name = "created_at_ms")
    val createdAtMs: Long,
)
