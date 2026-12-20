package io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain

import android.content.Context
import androidx.annotation.StringRes
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R

/**
 * 持久化在 Room 与前台服务通知中的自动抢活动系统消息编码器。
 * 将应用内生成的系统状态与默认标题编码为语言无关的标记串，在界面与通知展示时按当前应用语言本地化渲染，
 * 同时保持上游平台返回的原始中文/动态消息原样透传。
 */
object PocketUniGrabMessageCodec {
    private const val PREFIX = "@pu_msg:"

    const val MONITORING_DRY_RUN = "${PREFIX}monitoring_dry_run"
    const val MONITORING_WAITING = "${PREFIX}monitoring_waiting"
    const val STOPPED_MANUAL = "${PREFIX}stopped_manual"
    const val STOPPED_ACCESS_REVOKED = "${PREFIX}stopped_access_revoked"
    const val STOPPED_ACCOUNT_REMOVED = "${PREFIX}stopped_account_removed"
    const val STOPPED_APP_RESTARTED = "${PREFIX}stopped_app_restarted"
    const val STOPPED_FROM_NOTIFICATION = "${PREFIX}stopped_notification"
    const val STOPPED_SYSTEM_TIMEOUT = "${PREFIX}stopped_timeout"

    const val EVENT_SCHEDULED = "${PREFIX}event_scheduled"
    const val EVENT_JOINED = "${PREFIX}event_joined"
    const val EVENT_DRY_RUN = "${PREFIX}event_dry_run"
    const val EVENT_SKIPPED = "${PREFIX}event_skipped"
    const val EVENT_MATERIAL_REQUIRED = "${PREFIX}event_material_required"
    const val EVENT_FAILED = "${PREFIX}event_failed"
    const val EVENT_COMPLETED = "${PREFIX}event_completed"
    const val EVENT_CANCELLED = "${PREFIX}event_cancelled"
    const val EVENT_JOB_FAILED = "${PREFIX}event_job_failed"

    const val TITLE_ALL = "${PREFIX}title_all"

    private const val EVENT_CLOCK_PREFIX = "${PREFIX}event_clock:"
    private const val EVENT_ATTEMPT_PREFIX = "${PREFIX}event_attempt:"
    private const val TITLE_SINGLE_PREFIX = "${PREFIX}title_single:"
    private const val TITLE_MULTI_PREFIX = "${PREFIX}title_multi:"
    private const val TITLE_KEYWORDS_PREFIX = "${PREFIX}title_keywords:"
    private const val TITLE_CATEGORIES_PREFIX = "${PREFIX}title_categories:"

    fun eventClockCalibrated(offsetMs: Long): String = "$EVENT_CLOCK_PREFIX$offsetMs"

    fun eventAttemptFailed(attempt: Int): String = "$EVENT_ATTEMPT_PREFIX$attempt"

    fun titleSingle(activityId: Long): String = "$TITLE_SINGLE_PREFIX$activityId"

    fun titleMulti(count: Int): String = "$TITLE_MULTI_PREFIX$count"

    fun titleKeywords(joinedKeywords: String): String = "$TITLE_KEYWORDS_PREFIX$joinedKeywords"

    fun titleCategories(joinedCategories: String): String = "$TITLE_CATEGORIES_PREFIX$joinedCategories"

    /** 按事件类型返回本地化展示名称资源 ID（避免直接向最终用户暴露内部事件机器码）。 */
    @StringRes
    fun eventTypeLabelRes(eventType: String): Int = when (eventType) {
        "scheduled" -> R.string.pocketuni_grab_event_scheduled
        "joined" -> R.string.pocketuni_grab_event_joined
        "dry_run" -> R.string.pocketuni_grab_event_dry_run
        "skipped" -> R.string.pocketuni_grab_event_skipped
        "material_required" -> R.string.pocketuni_grab_event_material_required
        "attempt_failed" -> R.string.pocketuni_grab_event_attempt_failed
        "failed" -> R.string.pocketuni_grab_event_failed
        "clock_calibrated" -> R.string.pocketuni_grab_event_clock_calibrated
        "info" -> R.string.pocketuni_grab_event_info
        "completed" -> R.string.pocketuni_grab_event_completed
        "cancelled" -> R.string.pocketuni_grab_event_cancelled
        "job_failed" -> R.string.pocketuni_grab_event_job_failed
        else -> R.string.pocketuni_grab_event_other
    }

    /** 将系统消息编码解析为当前语言文本；非编码串原样返回。 */
    fun resolve(context: Context, raw: String): String {
        if (!raw.startsWith(PREFIX)) return raw
        STATIC_RES_MAP[raw]?.let { return context.getString(it) }
        return when {
            raw.startsWith(EVENT_CLOCK_PREFIX) -> {
                context.getString(R.string.pocketuni_grab_event_msg_clock_calibrated)
            }
            raw.startsWith(EVENT_ATTEMPT_PREFIX) -> {
                val attempt = raw.removePrefix(EVENT_ATTEMPT_PREFIX).toIntOrNull() ?: 1
                context.getString(R.string.pocketuni_grab_event_msg_attempt_failed, attempt)
            }
            raw.startsWith(TITLE_SINGLE_PREFIX) -> {
                val id = raw.removePrefix(TITLE_SINGLE_PREFIX).toLongOrNull() ?: 0L
                context.getString(R.string.pocketuni_grab_title_single, id)
            }
            raw.startsWith(TITLE_MULTI_PREFIX) -> {
                val count = raw.removePrefix(TITLE_MULTI_PREFIX).toIntOrNull() ?: 0
                context.getString(R.string.pocketuni_grab_title_multi, count)
            }
            raw.startsWith(TITLE_KEYWORDS_PREFIX) -> {
                val keywords = raw.removePrefix(TITLE_KEYWORDS_PREFIX)
                context.getString(R.string.pocketuni_grab_title_keywords, keywords)
            }
            raw.startsWith(TITLE_CATEGORIES_PREFIX) -> {
                val categories = raw.removePrefix(TITLE_CATEGORIES_PREFIX)
                context.getString(R.string.pocketuni_grab_title_categories, categories)
            }
            else -> raw.removePrefix(PREFIX)
        }
    }

    private val STATIC_RES_MAP: Map<String, Int> = mapOf(
        MONITORING_DRY_RUN to R.string.pocketuni_grab_msg_monitoring_dry_run,
        MONITORING_WAITING to R.string.pocketuni_grab_msg_monitoring_waiting,
        STOPPED_MANUAL to R.string.pocketuni_grab_msg_stopped_manual,
        STOPPED_ACCESS_REVOKED to R.string.pocketuni_grab_msg_stopped_access_revoked,
        STOPPED_ACCOUNT_REMOVED to R.string.pocketuni_grab_msg_stopped_account_removed,
        STOPPED_APP_RESTARTED to R.string.pocketuni_grab_msg_stopped_app_restarted,
        STOPPED_FROM_NOTIFICATION to R.string.pocketuni_grab_msg_stopped_notification,
        STOPPED_SYSTEM_TIMEOUT to R.string.pocketuni_grab_msg_stopped_timeout,
        EVENT_SCHEDULED to R.string.pocketuni_grab_event_msg_scheduled,
        EVENT_JOINED to R.string.pocketuni_grab_event_msg_joined,
        EVENT_DRY_RUN to R.string.pocketuni_grab_event_msg_dry_run,
        EVENT_SKIPPED to R.string.pocketuni_grab_event_msg_skipped,
        EVENT_MATERIAL_REQUIRED to R.string.pocketuni_grab_event_msg_material_required,
        EVENT_FAILED to R.string.pocketuni_grab_event_msg_failed,
        EVENT_COMPLETED to R.string.pocketuni_grab_event_msg_completed,
        EVENT_CANCELLED to R.string.pocketuni_grab_event_msg_cancelled,
        EVENT_JOB_FAILED to R.string.pocketuni_grab_event_msg_job_failed,
        TITLE_ALL to R.string.pocketuni_grab_title_all,
    )
}
