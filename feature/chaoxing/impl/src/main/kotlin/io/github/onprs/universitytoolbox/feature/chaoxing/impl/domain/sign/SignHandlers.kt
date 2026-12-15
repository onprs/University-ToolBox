package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActiveDetail
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActivityStatus
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingPreSignPageInfo
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingQrParser
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSignType
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.StuSignSubmitParams
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.CoordinateConverter
import javax.inject.Inject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 预加载页报告的活动状态：已结束。 */
private const val PRE_SIGN_ACTIVITY_ENDED = 2

/**
 * 普通点击签到及无拍照要求签退策略处理器。
 */
class NormalSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(
        ChaoxingSignType.NORMAL,
        ChaoxingSignType.SIGN_OUT,
    )

    override fun canHandle(detail: ChaoxingActiveDetail): Boolean =
        (detail.signType == ChaoxingSignType.NORMAL || detail.signType == ChaoxingSignType.SIGN_OUT) &&
            !detail.requiresPhoto

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? = ensureOptionalLocationPresent(
        detail,
        request,
        "该活动开启了位置范围校验，请先选择签到地点",
    )

    override suspend fun execute(
        account: SignAccountIdentity,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult {
        val missingLoc = ensureOptionalLocationPresent(detail, request, "该活动开启了位置范围校验，请先选择签到地点")
        if (missingLoc != null) {
            return missingLoc
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request),
        )
    }
}

/**
 * 拍照签到（含要求拍照的签退活动 `activeType=74, ifphoto=1`）策略处理器。
 * 流程：预加载签到页 -> 获取云盘 `_token` -> 上传图片取得 `objectId` -> 提交 `stuSignajax`。
 */
class PhotoSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(
        ChaoxingSignType.PHOTO,
        ChaoxingSignType.SIGN_OUT,
    )

    override fun canHandle(detail: ChaoxingActiveDetail): Boolean = detail.requiresPhoto

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        val photoBytes = request.photoBytes
        val hasPhoto = !request.preUploadedObjectId.isNullOrBlank() ||
            (photoBytes != null && photoBytes.isNotEmpty())
        if (!hasPhoto) {
            return SignExecutionResult.RequiresExtraInput(
                missingField = SignMissingField.PHOTO_IMAGE,
                message = "该签到需要上传现场照片",
            )
        }
        return ensureOptionalLocationPresent(detail, request, "该签到开启了位置范围校验，请先选择签到地点")
    }

    override suspend fun execute(
        account: SignAccountIdentity,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult {
        val objectId = when (val photoRes = resolvePhotoObjectId(account, request)) {
            is AppResult.Success -> photoRes.data
            is AppResult.Failure -> return photoRes.error.toSignFailure()
        } ?: return SignExecutionResult.RequiresExtraInput(
            missingField = SignMissingField.PHOTO_IMAGE,
            message = "该签到需要上传现场照片",
        )

        val missingLoc = ensureOptionalLocationPresent(detail, request, "该签到开启了位置范围校验，请先选择签到地点")
        if (missingLoc != null) {
            return missingLoc
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                objectId = objectId,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request),
        )
    }

    private suspend fun resolvePhotoObjectId(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
    ): AppResult<String?> {
        val preUploaded = request.preUploadedObjectId?.takeIf { it.isNotBlank() }
        if (preUploaded != null) {
            return AppResult.Success(preUploaded)
        }
        val photoBytes = request.photoBytes
        if (photoBytes == null || photoBytes.isEmpty()) {
            return AppResult.Success(null)
        }
        val token = when (val tokenRes = remoteDataSource.requestPanUploadToken(account.accountId)) {
            is AppResult.Success -> tokenRes.data
            is AppResult.Failure -> return tokenRes
        }
        return remoteDataSource.uploadSignPhoto(
            accountId = account.accountId,
            uid = account.uid,
            token = token,
            fileName = request.photoFileName.orEmpty().ifBlank { "sign_photo.jpg" },
            imageBytes = photoBytes,
        )
    }
}

/**
 * 二维码扫码签到策略处理器（对接 `:core:scanner` 扫描结果或跳转 URL）。
 */
class QrCodeSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(ChaoxingSignType.QR_CODE)

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        if (request.enc.isNullOrBlank()) {
            val rawQr = request.rawQrContent?.trim().orEmpty()
            if (rawQr.isEmpty()) {
                return SignExecutionResult.RequiresExtraInput(
                    missingField = SignMissingField.QR_CODE_ENC,
                    message = "请先扫描课堂展示的签到二维码",
                )
            }
            val recognizable = ChaoxingQrParser.parse(rawQr) != null || rawQr.toHttpUrlOrNull() != null
            if (!recognizable) {
                return SignExecutionResult.Rejected("无法识别的签到二维码内容，请重新扫描")
            }
        }
        return ensureOptionalLocationPresent(detail, request, "该二维码签到要求位置范围校验，请先选择签到地点")
    }

    override suspend fun execute(
        account: SignAccountIdentity,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult {
        val resolvedEnc = when (val encRes = resolveQrEnc(account, request)) {
            is AppResult.Success -> encRes.data
            is AppResult.Failure -> return encRes.error.toSignFailure()
        } ?: return SignExecutionResult.RequiresExtraInput(
            missingField = SignMissingField.QR_CODE_ENC,
            message = "请先扫描课堂展示的签到二维码",
        )

        val missingLoc = ensureOptionalLocationPresent(detail, request, "该二维码签到要求位置范围校验，请先选择签到地点")
        if (missingLoc != null) {
            return missingLoc
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                enc = resolvedEnc,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request),
        )
    }

    private suspend fun resolveQrEnc(account: SignAccountIdentity, request: SignExecutionRequest): AppResult<String?> {
        val directEnc = request.enc?.takeIf { it.isNotBlank() }
        if (directEnc != null) {
            return AppResult.Success(directEnc)
        }
        val rawQr = request.rawQrContent?.takeIf { it.isNotBlank() } ?: return AppResult.Success(null)
        val directParsed = ChaoxingQrParser.parse(rawQr)?.enc
        if (directParsed != null) {
            return AppResult.Success(directParsed)
        }
        return when (
            val redirectRes = remoteDataSource.resolveQrPayload(
                accountId = account.accountId,
                rawQrContent = rawQr,
                userAgent = account.clientUserAgent,
            )
        ) {
            is AppResult.Success -> AppResult.Success(redirectRes.data.enc)
            is AppResult.Failure -> redirectRes
        }
    }
}

/**
 * 指定位置签到策略处理器。
 */
class LocationSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(ChaoxingSignType.LOCATION)

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? = validateSignCoordinates(
        latitude = request.latitude,
        longitude = request.longitude,
        missingMessage = "请先确认或选取当前签到经纬度坐标",
    )

    override suspend fun execute(
        account: SignAccountIdentity,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult {
        val lat = request.latitude
        val lng = request.longitude
        val validationError = validateSignCoordinates(
            latitude = lat,
            longitude = lng,
            missingMessage = "请先确认或选取当前签到经纬度坐标",
        )
        if (validationError != null) {
            return validationError
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                latitude = lat.toString(),
                longitude = lng.toString(),
                address = request.address ?: detail.locationText.orEmpty(),
                ifTiJiao = "1",
                validate = request.captchaValidate,
            ),
        )
    }
}

/**
 * 手势签到与数字签到码策略处理器。
 */
class CodeAndGestureSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(
        ChaoxingSignType.GESTURE,
        ChaoxingSignType.SIGN_CODE,
    )

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? = validateCodeAndLocationInputs(
        code = request.signCode?.trim().orEmpty(),
        detail = detail,
        request = request,
    )

    override suspend fun execute(
        account: SignAccountIdentity,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult {
        val code = request.signCode?.trim().orEmpty()
        val missingInput = validateCodeAndLocationInputs(code, detail, request)
        if (missingInput != null) {
            return missingInput
        }

        when (
            val checkRes = remoteDataSource.checkSignCode(
                accountId = account.accountId,
                activeId = detail.activeId,
                signCode = code,
                userAgent = account.clientUserAgent,
            )
        ) {
            is AppResult.Success -> if (!checkRes.data) {
                return SignExecutionResult.Rejected("手势或签到码校验未通过")
            }

            is AppResult.Failure -> return checkRes.error.toSignFailure()
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                signCode = code,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request),
        )
    }

    private fun validateCodeAndLocationInputs(
        code: String,
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        if (code.isEmpty()) {
            val prompt = if (detail.signType == ChaoxingSignType.GESTURE) {
                "请输入手势轨迹序号（如 1235789）"
            } else {
                "请输入教师公布的签到码"
            }
            return SignExecutionResult.RequiresExtraInput(SignMissingField.SIGN_CODE, prompt)
        }
        return ensureOptionalLocationPresent(detail, request, "该签到开启了位置范围校验，请先选择签到地点")
    }
}

/**
 * 插件化签到策略统一调度器：负责前置详情拉取、行为验证码挂起拦截与策略匹配执行。
 */
class SignStrategyDispatcher @Inject constructor(
    private val remoteDataSource: ChaoxingRemoteDataSource,
    private val handlers: Set<@JvmSuppressWildcards SignActionHandler>,
) {
    /**
     * 执行单账号签到：拉取该账号最新活动详情 -> 本地参数校验 -> 预加载并校验环境 -> 路由执行。
     */
    suspend fun dispatch(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail? = null,
    ): SignDispatchOutcome {
        val usablePrefetched = prefetchedDetail?.takeIf { it.activeId == request.activeId }
        val detailResult = usablePrefetched?.let { AppResult.Success(it) }
            ?: remoteDataSource.fetchActiveDetail(
                accountId = account.accountId,
                activeId = request.activeId,
                userAgent = account.clientUserAgent,
            )
        return when (detailResult) {
            is AppResult.Failure -> SignDispatchOutcome(detailResult.error.toSignFailure())
            is AppResult.Success -> executeWithEnvironment(
                account = account,
                request = request,
                detail = detailResult.data,
                usedPrefetchedDetail = usablePrefetched != null,
            )
        }
    }

    private suspend fun executeWithEnvironment(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
        usedPrefetchedDetail: Boolean,
    ): SignDispatchOutcome {
        val resolvedRequest = request.withAccountClazzId(detail)
        val baseProbe = buildEnvironmentProbe(account, request, detail, resolvedRequest, usedPrefetchedDetail)

        val handler = when (val selection = selectHandler(detail, resolvedRequest)) {
            is HandlerSelection.Rejected -> return SignDispatchOutcome(selection.result, baseProbe)
            is HandlerSelection.Ready -> selection.handler
        }

        val preSignResult = loadPreSign(account, resolvedRequest, detail)
        if (preSignResult is AppResult.Failure) {
            return SignDispatchOutcome(preSignResult.error.toSignFailure(), baseProbe)
        }

        val preSign = (preSignResult as AppResult.Success).data
        val environmentRejection = validatePreSignEnvironment(preSign, account, resolvedRequest, detail)
        return SignDispatchOutcome(
            result = environmentRejection ?: handler.execute(account, detail, resolvedRequest),
            environment = baseProbe.withPreSign(preSign),
        )
    }

    private fun selectHandler(detail: ChaoxingActiveDetail, request: SignExecutionRequest): HandlerSelection {
        val preconditionRejection = validateDetailPreconditions(detail, request)
        if (preconditionRejection != null) {
            return HandlerSelection.Rejected(preconditionRejection)
        }
        val handler = handlers.firstOrNull { it.canHandle(detail) }
            ?: return HandlerSelection.Rejected(
                SignExecutionResult.Failed(DomainError.Unsupported("暂不支持该活动类型 (${detail.signType})")),
            )
        val localInputRejection = handler.validateLocalInputs(detail, request)
        return if (localInputRejection != null) {
            HandlerSelection.Rejected(localInputRejection)
        } else {
            HandlerSelection.Ready(handler)
        }
    }

    private sealed interface HandlerSelection {
        data class Ready(val handler: SignActionHandler) : HandlerSelection

        data class Rejected(val result: SignExecutionResult) : HandlerSelection
    }

    private suspend fun loadPreSign(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
    ): AppResult<ChaoxingPreSignPageInfo> = remoteDataSource.preSign(
        accountId = account.accountId,
        courseId = request.courseId,
        clazzId = request.clazzId,
        activeId = detail.activeId,
        uid = account.uid,
        userAgent = account.clientUserAgent,
    )

    /** 预加载页与提交必须指向同一账号、同一课程、同一班级；只比对页面实际下发的字段。 */
    private fun validatePreSignEnvironment(
        info: ChaoxingPreSignPageInfo,
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
    ): SignExecutionResult? = validatePreSignStatus(info, detail.isSignOut)
        ?: validatePreSignIdentity(info, account, request, detail)

    /**
     * 活动终态以页面结构化 `activeStatus` 为准；已签仅采信强提示，且签退活动必须在提交后由服务端判定。
     */
    private fun validatePreSignStatus(info: ChaoxingPreSignPageInfo, isSignOut: Boolean): SignExecutionResult? {
        if (info.activeStatus == PRE_SIGN_ACTIVITY_ENDED) {
            return SignExecutionResult.Rejected("签到活动已结束")
        }
        val statusHint = info.statusHint.orEmpty()
        val explicitSigned = statusHint.contains("您已签到") || statusHint.contains("已签到过了")
        if (!isSignOut && explicitSigned) {
            return SignExecutionResult.AlreadySigned(statusHint)
        }
        return null
    }

    private fun validatePreSignIdentity(
        info: ChaoxingPreSignPageInfo,
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
    ): SignExecutionResult? = validatePreSignActiveId(info, detail)
        ?: validatePreSignClass(info, request)
        ?: validatePreSignCourse(info, request)
        ?: validatePreSignUid(info, account)

    private fun validatePreSignActiveId(
        info: ChaoxingPreSignPageInfo,
        detail: ChaoxingActiveDetail,
    ): SignExecutionResult? {
        val pageActiveId = info.activeId?.takeIf { it > 0L } ?: return null
        return if (pageActiveId != detail.activeId) {
            SignExecutionResult.Rejected("签到页与目标活动不一致，请重新进入签到页")
        } else {
            null
        }
    }

    private fun validatePreSignClass(
        info: ChaoxingPreSignPageInfo,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        val pageClassId = info.classId?.takeIf { it > 0L } ?: return null
        return if (pageClassId != request.clazzId) {
            SignExecutionResult.Rejected("该账号所在班级与当前课程班级不一致，请确认该账号已加入本课程班级后重试")
        } else {
            null
        }
    }

    private fun validatePreSignCourse(
        info: ChaoxingPreSignPageInfo,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        val pageCourseId = info.courseId?.takeIf { it > 0L } ?: return null
        return if (pageCourseId != request.courseId) {
            SignExecutionResult.Rejected("签到页课程与当前课程不一致，请重新进入签到页")
        } else {
            null
        }
    }

    private fun validatePreSignUid(info: ChaoxingPreSignPageInfo, account: SignAccountIdentity): SignExecutionResult? {
        val pagePuid = info.puid?.takeIf { it > 0L } ?: return null
        val uid = account.uid.toLongOrNull() ?: return null
        return if (pagePuid != uid) {
            SignExecutionResult.Rejected("签到页身份与当前账号不一致，请重新登录后重试")
        } else {
            null
        }
    }

    private fun buildEnvironmentProbe(
        account: SignAccountIdentity,
        originalRequest: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
        appliedRequest: SignExecutionRequest,
        usedPrefetchedDetail: Boolean,
    ): SignEnvironmentProbe = SignEnvironmentProbe(
        activeId = detail.activeId,
        accountUid = account.uid,
        accountFid = account.fid,
        requestCourseId = appliedRequest.courseId,
        requestedClazzId = originalRequest.clazzId,
        detailClazzId = detail.clazzId,
        appliedClazzId = appliedRequest.clazzId,
        detailSignType = detail.signType.name,
        usedPrefetchedDetail = usedPrefetchedDetail,
    )

    private fun validateDetailPreconditions(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? = when {
        detail.activityStatus == ChaoxingActivityStatus.ENDED ->
            SignExecutionResult.Rejected("签到活动已结束")
        detail.activityStatus == ChaoxingActivityStatus.NOT_STARTED ->
            SignExecutionResult.Rejected("签到活动尚未开始")
        detail.requiresCaptcha && request.captchaValidate.isNullOrBlank() ->
            SignExecutionResult.RequiresCaptcha(
                captchaId = ChaoxingEndpointConfig.DEFAULT_CAPTCHA_ID,
                activeId = detail.activeId,
                message = "服务端触发行为验证码校验，请完成验证后继续",
            )
        detail.requireFace || detail.requireWeChat ->
            SignExecutionResult.Rejected("该活动开启了人脸或微信专属核验，暂不支持自动代签")
        else -> null
    }
}

/** 活动详情由当前账号自己的接口下发，其 `clazzid` 即该账号的真实班级。 */
private fun SignExecutionRequest.withAccountClazzId(detail: ChaoxingActiveDetail): SignExecutionRequest =
    if (detail.clazzId > 0L && detail.clazzId != clazzId) {
        copy(clazzId = detail.clazzId)
    } else {
        this
    }

private fun SignEnvironmentProbe.withPreSign(info: ChaoxingPreSignPageInfo): SignEnvironmentProbe = copy(
    preSignActiveId = info.activeId,
    preSignClassId = info.classId,
    preSignCourseId = info.courseId,
    preSignPuid = info.puid,
    preSignFid = info.fid,
    preSignStatusHint = info.statusHint,
    preSignActiveStatus = info.activeStatus,
)

private fun ensureOptionalLocationPresent(
    detail: ChaoxingActiveDetail,
    request: SignExecutionRequest,
    missingMessage: String,
): SignExecutionResult? = if (detail.requiresLocation) {
    validateSignCoordinates(
        latitude = request.latitude,
        longitude = request.longitude,
        missingMessage = missingMessage,
    )
} else {
    null
}

private fun validateSignCoordinates(
    latitude: Double?,
    longitude: Double?,
    missingMessage: String,
): SignExecutionResult? = when {
    latitude == null || longitude == null -> SignExecutionResult.RequiresExtraInput(
        missingField = SignMissingField.LOCATION_COORDINATE,
        message = missingMessage,
    )

    !CoordinateConverter.isValidTargetCoordinate(latitude, longitude) -> SignExecutionResult.RequiresExtraInput(
        missingField = SignMissingField.LOCATION_COORDINATE,
        message = "当前经纬度超出有效范围（纬度 -90~90，经度 -180~180），请检查或重新选点",
    )

    else -> null
}

private fun StuSignSubmitParams.withOptionalLocation(
    detail: ChaoxingActiveDetail,
    request: SignExecutionRequest,
): StuSignSubmitParams {
    val lat = request.latitude
    val lng = request.longitude
    return if (CoordinateConverter.isValidTargetCoordinate(lat, lng)) {
        copy(
            latitude = lat.toString(),
            longitude = lng.toString(),
            address = request.address ?: detail.locationText.orEmpty(),
            ifTiJiao = "1",
        )
    } else {
        this
    }
}

private suspend fun submitAndMap(
    remoteDataSource: ChaoxingRemoteDataSource,
    account: SignAccountIdentity,
    params: StuSignSubmitParams,
): SignExecutionResult {
    val enriched = params.copy(
        deviceCode = params.deviceCode ?: account.deviceCode.takeIf { it.isNotBlank() },
        clientUserAgent = params.clientUserAgent ?: account.clientUserAgent?.takeIf { it.isNotBlank() },
    )
    return when (val res = remoteDataSource.submitStuSignAjax(account.accountId, enriched)) {
        is AppResult.Success -> res.data.toExecutionResult(enriched.activeId)
        is AppResult.Failure -> res.error.toSignFailure()
    }
}

private fun DomainError.toSignFailure(): SignExecutionResult = when (this) {
    is DomainError.Unauthorized -> SignExecutionResult.SessionExpired(message)
    else -> SignExecutionResult.Failed(this)
}
