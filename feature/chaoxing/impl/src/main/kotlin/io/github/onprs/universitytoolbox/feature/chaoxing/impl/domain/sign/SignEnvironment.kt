package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign

/**
 * 单次签到请求在服务端建立的环境上下文快照。
 */
data class SignEnvironmentProbe(
    val activeId: Long,
    val preSignActiveId: Long? = null,
    val accountUid: String,
    val accountFid: String,
    val requestCourseId: Long,
    val requestedClazzId: Long,
    val detailClazzId: Long,
    val appliedClazzId: Long,
    val detailSignType: String,
    val usedPrefetchedDetail: Boolean,
    val usedWarmedPreSign: Boolean = false,
    val preSignClassId: Long? = null,
    val preSignCourseId: Long? = null,
    val preSignPuid: Long? = null,
    val preSignFid: String? = null,
    val preSignStatusHint: String? = null,
    val preSignActiveStatus: Int? = null,
    val preSignAttendStatus: Int? = null,
    val preSignExpired: Boolean = false,
    val preSignNoPermission: Boolean = false,
)

/**
 * 单账号签到调度结果：除业务结果外显式带回本次环境探针，避免依赖全局共享状态。
 */
data class SignDispatchOutcome(val result: SignExecutionResult, val environment: SignEnvironmentProbe? = null)
