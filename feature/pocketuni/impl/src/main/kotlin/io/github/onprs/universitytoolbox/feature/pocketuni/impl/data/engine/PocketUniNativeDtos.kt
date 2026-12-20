package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * PocketUni 原生桥接 v1 统一响应信封与核心业务 DTO。
 * 字段命名严格对齐 `github.com/onprs/PocketUni/bridge` 规范。
 */
@Serializable
data class PuEnvelopeResponse(
    @SerialName("api_version")
    val apiVersion: String = "v1",
    @SerialName("call_id")
    val callId: String = "",
    val ok: Boolean = false,
    val data: JsonElement? = null,
    val error: PuBridgeError? = null,
)

@Serializable
data class PuBridgeError(
    val code: String = "",
    val message: String = "",
    @SerialName("http_status")
    val httpStatus: Int = 0,
    val retryable: Boolean = false,
    @SerialName("upstream_code")
    val upstreamCode: Int = 0,
    val details: JsonObject? = null,
)

@Serializable
data class PuHandleResult(val handle: Long = 0L)

@Serializable
data class PuSessionDto(val token: String = "", val sid: Long = 0L, val deadline: Long = 0L, val device: String = "")

@Serializable
data class PuClockOffsetResult(
    @SerialName("offset_ms")
    val offsetMs: Long = 0L,
    @SerialName("now_unix")
    val nowUnix: Long = 0L,
)

@Serializable
data class PuSchoolDto(val id: Long = 0L, val name: String = "", val short: String = "", val casUrl: String = "")

@Serializable
data class PuSchoolListResult(val list: List<PuSchoolDto> = emptyList())

@Serializable
data class PuLoginRequestDto(
    val userName: String,
    val password: String,
    val sid: Long,
    val device: String = PocketUniNativeGateway.DEFAULT_DEVICE,
    val type: Int = 0,
    val phone: String = "",
    val code: String = "",
    val ticket: String = "",
)

@Serializable
data class PuMobileLoginDto(
    val needCheck: Boolean = false,
    val sid: Long = 0L,
    val username: String = "",
    val phone: String = "",
)

@Serializable
data class PuUserAvatarDto(val id: Long = 0L, val url: String = "", val name: String = "")

@Serializable
data class PuUserInfoDto(
    val id: Long = 0L,
    val sid: Long = 0L,
    val username: String = "",
    val realname: String = "",
    val nickname: String = "",
    val mobile: String = "",
    val className: String = "",
    val major: String = "",
    val collegeName: String = "",
    val year: String = "",
    val creditName: String = "",
    val avatar: PuUserAvatarDto = PuUserAvatarDto(),
)

@Serializable
data class PuLoginResultDto(
    val token: String = "",
    val sid: Long = 0L,
    val deadline: Long = 0L,
    val baseUserInfo: PuUserInfoDto = PuUserInfoDto(),
    val mobileLogin: PuMobileLoginDto = PuMobileLoginDto(),
)

@Serializable
data class PuUserHomeStatsDto(
    val showAddEvent: Int = 0,
    val credit: Double = 0.0,
    val cx: String = "",
    val event: Int = 0,
    val tribe: Int = 0,
    val puAmount: Double = 0.0,
    val star: Double = 0.0,
)

@Serializable
data class PuPageInfoDto(val count: Int = 0, val total: Int = 0, val page: Int = 1, val limit: Int = 10)

@Serializable
data class PuActivityListQueryDto(
    val page: Int = 1,
    val limit: Int = 20,
    val sort: Int = 0,
    val title: String = "",
    val puType: Int? = null,
    val status: Int = 0,
    val categorys: List<Long> = emptyList(),
    val subCategoryId: List<Long> = emptyList(),
    val cids: List<Long> = emptyList(),
    val oids: List<Long> = emptyList(),
    val tids: List<Long> = emptyList(),
    val allowYears: List<Long> = emptyList(),
    val allowTribes: List<Long> = emptyList(),
    val isAudit: List<Int> = emptyList(),
    val jx: List<Int> = emptyList(),
    val jxModule: List<Int> = emptyList(),
)

@Serializable
data class PuActivityListItemDto(
    val id: Long = 0L,
    val name: String = "",
    val logo: String = "",
    val credit: Double = 0.0,
    val puAmount: Double = 0.0,
    val allowUserCount: Int = 0,
    val startTime: String = "",
    val startTimeValue: String = "",
    val endTime: String = "",
    val statusName: String = "",
    val allowJoinCount: Int = 0,
    val joinType: Int = 0,
    val joinStartTime: String = "",
    val signType: Int = 0,
    val puType: Int = 0,
    val joinUserCount: Int = 0,
    val star: Double = 0.0,
)

@Serializable
data class PuActivityListResultDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuActivityListItemDto> = emptyList(),
)

@Serializable
data class PuActivityFilterOptionDto(
    val id: Long = 0L,
    val name: String = "",
    val cid: Long = 0L,
    val oid: Long = 0L,
    val type: Int = 0,
    val type2: Int = 0,
    val type3: Int = 0,
    val type4: Int = 0,
    val infoList: List<PuActivityFilterOptionDto> = emptyList(),
) {
    /** 按所属分组键解析平台实际生效的选项 ID（`cids` 优先 `cid`，`oids` 优先 `oid`）。 */
    fun effectiveIdForGroup(groupKey: String): Long = when (groupKey) {
        "cids" -> cid.takeIf { it > 0L } ?: id
        "oids" -> oid.takeIf { it > 0L } ?: id
        else -> id.takeIf { it > 0L } ?: cid.takeIf { it > 0L } ?: oid
    }
}

@Serializable
data class PuActivityFilterGroupDto(
    val key: String = "",
    val key2: String = "",
    val name: String = "",
    val infoList: List<PuActivityFilterOptionDto> = emptyList(),
)

@Serializable
data class PuActivityFilterListResultDto(val list: List<PuActivityFilterGroupDto> = emptyList())

@Serializable
data class PuActivityOrgDto(val id: Long = 0L, val name: String = "")

@Serializable
data class PuActivityAttachmentDto(val id: Long = 0L, val name: String = "", val url: String = "")

@Serializable
data class PuActivityBaseInfoDto(
    val name: String = "",
    val logo: String = "",
    val tribeName: String = "",
    val creatorName: String = "",
    val statusName: String = "",
    val categoryId: Long = 0L,
    val categoryName: String = "",
    val subCategoryId: Long = 0L,
    val levelName: String = "",
    val credit: Double = 0.0,
    val puAmount: Double = 0.0,
    val joinStartTime: String = "",
    val joinEndTime: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val address: String = "",
    val allowUserCount: Int = 0,
    val joinUserCount: Int = 0,
    val signInUserCount: Int = 0,
    val signOutUserCount: Int = 0,
    val description: String = "",
    val joinType: Int = 0,
    val signType: Int = 0,
    val signPlace: String = "",
    val needSignOut: Int = 0,
    val contact: String = "",
    val contactPhone: String = "",
    val signStartTime: String = "",
    val signOutStartTime: String = "",
    val status: Int = 0,
    val attaches: List<PuActivityAttachmentDto> = emptyList(),
    val star: Double = 0.0,
)

@Serializable
data class PuActivityUserStatusDto(
    val hasJoin: Int = 0,
    val hasSignIn: Int = 0,
    val hasSignOut: Int = 0,
    val hasFinish: Int = 0,
    val hasXinde: Int = 0,
    val hasMidSign: Int = 0,
) {
    val isJoined: Boolean get() = hasJoin != 0
    val isSignedIn: Boolean get() = hasSignIn != 0
    val isSignedOut: Boolean get() = hasSignOut != 0
    val isFinished: Boolean get() = hasFinish != 0
}

@Serializable
data class PuActivityButtonDto(val name: String = "", val event: String = "")

@Serializable
data class PuActivityJoinStatusDto(
    val name: String = "",
    val cancelName: String = "",
    val ruleName: String = "",
    val joinStatus: Int = 0,
)

@Serializable
data class PuActivityEvaluateInfoDto(val averageStar: Double = 0.0)

enum class PuActivityPrimaryAction {
    EVALUATE,
    CANCEL_APPLY,
    CANCEL,
    JOIN,
    UNAVAILABLE,
}

@Serializable
data class PuActivityDetailDto(
    val baseInfo: PuActivityBaseInfoDto = PuActivityBaseInfoDto(),
    val userStatus: PuActivityUserStatusDto = PuActivityUserStatusDto(),
    val evaluateInfo: PuActivityEvaluateInfoDto = PuActivityEvaluateInfoDto(),
    val buttonInfo: List<PuActivityButtonDto> = emptyList(),
    val joinInfo: PuActivityButtonDto = PuActivityButtonDto(),
    val joinStatus: PuActivityJoinStatusDto = PuActivityJoinStatusDto(),
    val creditTipContent: String = "",
    val college: PuActivityOrgDto? = null,
    val org: PuActivityOrgDto? = null,
) {
    private val collectButton: PuActivityButtonDto?
        get() = buttonInfo.firstOrNull { btn ->
            val ev = btn.event.lowercase()
            ev in COLLECT_BUTTON_EVENTS || btn.name.contains("收藏")
        }

    private val primaryButton: PuActivityButtonDto?
        get() = buttonInfo.firstOrNull { btn ->
            val ev = btn.event.lowercase()
            ev !in COLLECT_BUTTON_EVENTS && !btn.name.contains("收藏")
        } ?: buttonInfo.getOrNull(1)

    val primaryActionEvent: String
        get() = primaryButton?.event.orEmpty().ifBlank { joinInfo.event }

    val primaryActionLabel: String
        get() = primaryButton?.name.orEmpty().ifBlank { joinInfo.name }

    val isCollected: Boolean
        get() {
            val btn = collectButton ?: return false
            val ev = btn.event.lowercase()
            return ev in UNCOLLECT_BUTTON_EVENTS || btn.name.contains("已收藏") || btn.name.contains("取消收藏")
        }

    val isEnded: Boolean
        get() = baseInfo.status == ACTIVITY_STATUS_ENDED || baseInfo.statusName == "已结束"

    val isNoJoinRequired: Boolean
        get() = baseInfo.joinType == JOIN_TYPE_NONE

    val isFull: Boolean
        get() = baseInfo.allowUserCount > 0 && baseInfo.joinUserCount >= baseInfo.allowUserCount

    val canScheduleGrab: Boolean
        get() {
            val ev = primaryActionEvent.lowercase()
            return !userStatus.isJoined &&
                !isEnded &&
                !isNoJoinRequired &&
                ev !in NON_JOINABLE_EVENTS
        }

    val resolvedPrimaryAction: PuActivityPrimaryAction
        get() {
            val ev = primaryActionEvent.lowercase()
            return when {
                ev == "evaluate" -> PuActivityPrimaryAction.EVALUATE
                ev == "cancel_apply" -> PuActivityPrimaryAction.CANCEL_APPLY
                ev == "cancel" -> PuActivityPrimaryAction.CANCEL
                ev == "join" -> if (!isEnded && !isNoJoinRequired) {
                    PuActivityPrimaryAction.JOIN
                } else {
                    PuActivityPrimaryAction.UNAVAILABLE
                }
                ev in NON_JOINABLE_EVENTS -> PuActivityPrimaryAction.UNAVAILABLE
                userStatus.isJoined -> if (isEnded) {
                    PuActivityPrimaryAction.UNAVAILABLE
                } else {
                    PuActivityPrimaryAction.CANCEL
                }
                isEnded || isNoJoinRequired || isFull -> PuActivityPrimaryAction.UNAVAILABLE
                ev.isBlank() && joinStatus.joinStatus != 0 -> PuActivityPrimaryAction.JOIN
                else -> PuActivityPrimaryAction.UNAVAILABLE
            }
        }
}

private const val ACTIVITY_STATUS_ENDED = 3
private const val JOIN_TYPE_NONE = 3
private val COLLECT_BUTTON_EVENTS = setOf("collect", "uncollect", "cancelcollect", "delcollect", "addcollect")
private val UNCOLLECT_BUTTON_EVENTS = setOf("uncollect", "cancelcollect", "delcollect")
private val NON_JOINABLE_EVENTS = setOf(
    "cancel",
    "cancel_apply",
    "evaluate",
    "signin",
    "signout",
    "sign_in",
    "sign_out",
    "ended",
    "full",
    "disabled",
)

@Serializable
data class PuJoinMaterialFieldDto(
    val id: Long = 0L,
    val title: String = "",
    val desc: String = "",
    val type: Int = 1,
    val must: Int = 0,
) {
    val isRequired: Boolean get() = must != 0
    val isAttachmentType: Boolean get() = type == ATTACHMENT_FIELD_TYPE

    companion object {
        const val ATTACHMENT_FIELD_TYPE = 3
    }
}

@Serializable
data class PuJoinMaterialListResultDto(val list: List<PuJoinMaterialFieldDto> = emptyList())

@Serializable
data class PuMaterialAttachmentDto(val url: String = "", val id: String = "")

@Serializable
data class PuMaterialAnswerDto(
    val mid: Long,
    val textVal: String = "",
    val attach: List<PuMaterialAttachmentDto> = emptyList(),
)

@Serializable
data class PuOperationResultDto(val message: String = "")

@Serializable
data class PuMyActivityDto(
    val id: Long = 0L,
    val name: String = "",
    val logo: String = "",
    val address: String = "",
    val joinStartTime: String = "",
    val joinEndTime: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val status: Int = 0,
    val credit: Double = 0.0,
    val puAmount: Double = 0.0,
    val allowUserCount: Int = 0,
    val joinUserCount: Int = 0,
    val creater: String = "",
    val signType: Int = 0,
    val joinStatus: Int = 0,
    val evaluateId: Long = 0L,
    val star: Double = 0.0,
    val activityStar: Double = 0.0,
)

@Serializable
data class PuMyActivityListResultDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuMyActivityDto> = emptyList(),
)

@Serializable
data class PuActivityNoticeDto(
    val id: Long = 0L,
    val title: String = "",
    val content: String = "",
    val createdAt: String = "",
    val pics: List<String> = emptyList(),
)

@Serializable
data class PuActivityNoticeListDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuActivityNoticeDto> = emptyList(),
)

@Serializable
data class PuActivityMemberDto(
    val id: Long = 0L,
    val uid: Long = 0L,
    val realname: String = "",
    val college: String = "",
    val major: String = "",
    val signName: String = "",
    val credit: Double = 0.0,
)

@Serializable
data class PuActivityMemberListDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuActivityMemberDto> = emptyList(),
)

@Serializable
data class PuActivityEvaluateDto(
    val id: Long = 0L,
    val realname: String = "",
    val collegeName: String = "",
    val star: Double = 0.0,
    val content: String = "",
    val createdAt: String = "",
    val pics: List<String> = emptyList(),
)

@Serializable
data class PuActivityEvaluateListDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuActivityEvaluateDto> = emptyList(),
)

@Serializable
data class PuActivityEvaluateRequestDto(val activityId: Long, val star: Double, val content: String)

@Serializable
data class PuCreditConvertDto(
    val totalCredit: Double = 0.0,
    val activityCredit: Double = 0.0,
    val applyCredit: Double = 0.0,
)

@Serializable
data class PuCreditRankDto(val rank: Int = 0, val over: Int = 0, val level: String = "")

@Serializable
data class PuCreditOverviewDto(
    val totalCredit: Double = 0.0,
    val activityCredit: Double = 0.0,
    val applyCredit: Double = 0.0,
    val convertCredit: PuCreditConvertDto = PuCreditConvertDto(),
    val pai: PuCreditRankDto = PuCreditRankDto(),
    val basicCredit: Double = 0.0,
    val appendCredit: Double = 0.0,
    val activityTime: Double = 0.0,
    val activityCount: Int = 0,
    val habitScore: Double = 0.0,
)

@Serializable
data class PuCreditModuleDto(
    val name: String = "",
    val credit: Double = 0.0,
    val isOther: Int = 0,
    val ids: List<Long> = emptyList(),
    val children: List<PuCreditModuleDto> = emptyList(),
)

@Serializable
data class PuCreditModulesDto(
    val credit: Double = 0.0,
    val convertCredit: Double = 0.0,
    val list: List<PuCreditModuleDto> = emptyList(),
)

@Serializable
data class PuCreditActivityRecordDto(
    val id: Long = 0L,
    val name: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val isSignIn: String = "",
    val isSignOut: String = "",
    val finishAt: String = "",
    val credit: Double = 0.0,
    val limitStr: String = "",
    val puAmount: Double = 0.0,
    val finishStatus: String = "",
    val finishReason: String = "",
    val noCreditReason: String = "",
    val isScored: String = "",
)

@Serializable
data class PuCreditActivityHistoryDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<PuCreditActivityRecordDto> = emptyList(),
)

@Serializable
data class PuCreditApplyHistoryDto(
    val pageInfo: PuPageInfoDto = PuPageInfoDto(),
    val list: List<JsonObject> = emptyList(),
)

@Serializable
data class PuGrabJobParamsDto(
    val ids: List<Long> = emptyList(),
    val query: PuActivityListQueryDto = PuActivityListQueryDto(page = 1, limit = 50, sort = 0, status = 0),
    @SerialName("title_contains")
    val titleContains: List<String> = emptyList(),
    @SerialName("exclude_title_contains")
    val excludeTitleContains: List<String> = emptyList(),
    @SerialName("poll_interval_ms")
    val pollIntervalMs: Long = 1_000L,
    @SerialName("retry_interval_ms")
    val retryIntervalMs: Long = 100L,
    @SerialName("retry_window_ms")
    val retryWindowMs: Long = 5_000L,
    @SerialName("max_attempts")
    val maxAttempts: Int = 0,
    @SerialName("pre_start_ms")
    val preStartMs: Long = 0L,
    @SerialName("join_timeout_ms")
    val joinTimeoutMs: Long = 10_000L,
    @SerialName("sync_time")
    val syncTime: Boolean = true,
    @SerialName("dry_run")
    val dryRun: Boolean = false,
    val once: Boolean = false,
    @SerialName("material_answers")
    val materialAnswers: List<PuMaterialAnswerDto> = emptyList(),
)

@Serializable
data class PuJobStartResultDto(
    @SerialName("job_id")
    val jobId: String = "",
    val method: String = "",
    @SerialName("started_at")
    val startedAt: String = "",
)

@Serializable
data class PuGrabSummaryDto(
    val discovered: Int = 0,
    val scheduled: Int = 0,
    val joined: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val materialRequired: Int = 0,
    val dryRun: Int = 0,
    val ignoredEnded: Int = 0,
    val attempts: Int = 0,
)

@Serializable
data class PuGrabEventPayloadDto(
    val type: String = "",
    val time: String = "",
    val activityId: Long = 0L,
    val name: String = "",
    val at: String = "",
    val attempt: Int = 0,
    val message: String = "",
    val error: String = "",
    val fields: List<PuJoinMaterialFieldDto> = emptyList(),
    val summary: PuGrabSummaryDto? = null,
    @SerialName("offset_ms")
    val offsetMs: Long? = null,
)

@Serializable
data class PuJobEventDto(
    val seq: Long = 0L,
    @SerialName("job_id")
    val jobId: String = "",
    val method: String = "",
    val type: String = "",
    val terminal: Boolean = false,
    val timestamp: String = "",
    val payload: JsonElement? = null,
    val error: PuBridgeError? = null,
)

@Serializable
data class PuJobPollResultDto(
    @SerialName("job_id")
    val jobId: String = "",
    val method: String = "",
    val done: Boolean = false,
    val status: String = "",
    @SerialName("oldest_seq")
    val oldestSeq: Long = 0L,
    @SerialName("last_seq")
    val lastSeq: Long = 0L,
    val truncated: Boolean = false,
    val events: List<PuJobEventDto> = emptyList(),
)
