package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 模拟校园跑本地保存的账号实体（主键格式：`studentNo@schoolCode@backendKey`）。
 * 密码与认证令牌均经 Google Tink 绑定账号 AAD 加密存储。
 */
@Entity(tableName = "schoolrun_accounts")
data class SchoolRunAccountEntity(
    @PrimaryKey val id: String,
    val studentNo: String,
    val displayName: String,
    val schoolCode: String,
    val schoolNumericId: Long,
    val schoolName: String,
    val backendPreset: String,
    val peBaseUrl: String,
    val whfBaseUrl: String?,
    val peOnly: Boolean,
    val encryptedPassword: String,
    val encryptedCampusToken: String,
    val encryptedWhfToken: String?,
    val isSelected: Boolean,
    val lastLoginAtEpochMs: Long,
    val createdAtEpochMs: Long,
)

/**
 * 本地操作账本批次实体：严格按 [accountId] 隔离，仅记录本模块上传或反推登记的记录 ID 以便安全回滚。
 * 服务端记录与统计始终实时拉取，不落盘缓存。
 */
@Entity(
    tableName = "schoolrun_ledger_batches",
    foreignKeys = [
        ForeignKey(
            entity = SchoolRunAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["accountId", "createdAtEpochMs"]),
    ],
)
data class SchoolRunLedgerBatchEntity(
    @PrimaryKey val batchId: String,
    val accountId: String,
    val direction: String,
    val requestedDays: Int,
    val recordIdsJson: String,
    val recordCount: Int,
    val validCount: Int,
    val invalidCount: Int,
    val validRunsBefore: Int?,
    val validRunsAfter: Int?,
    val source: String,
    val createdAtEpochMs: Long,
)
