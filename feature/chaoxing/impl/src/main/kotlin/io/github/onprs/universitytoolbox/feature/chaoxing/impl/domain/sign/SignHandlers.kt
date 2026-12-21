package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActiveDetail
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingActivityStatus
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingPreSignPageInfo
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingQrParser
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingQrPayload
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingSignType
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.StuSignSubmitParams
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.CoordinateConverter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 预加载页报告的活动状态：已结束。 */
private const val PRE_SIGN_ACTIVITY_ENDED = 2

/** 移动端预加载页 JS `signstatus` / `primaryAttend.status` 对应的已签状态集合（已签/代签/补签/迟到）。 */
private val SIGNED_PRE_SIGN_STATUSES = setOf(1, 2, 3, 9)

/** 预加载环境预热缓存默认有效期（毫秒）：覆盖举机扫码到提交的窗口，避免陈旧状态。 */
private const val WARM_UP_TTL_MS = 45_000L

/** 百度定位防作弊默认无伪造标记。 */
private const val DEFAULT_VP_PROBABILITY = "-1"
private const val DEFAULT_VP_STRATEGY = ""
private const val MOCK_DATA_STRATEGY_NONE = 0
private const val MOCK_DATA_PROBABILITY_NONE = -1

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
                courseId = request.courseId,
                clazzId = request.clazzId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                enc2 = request.captchaEnc2,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request, includeOuterAddressAndTiJiao = true),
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

    override fun canHandle(detail: ChaoxingActiveDetail): Boolean = detail.requiresPhoto &&
        (
            detail.signType == ChaoxingSignType.PHOTO ||
                detail.signType == ChaoxingSignType.NORMAL ||
                detail.signType == ChaoxingSignType.SIGN_OUT
            )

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
                courseId = request.courseId,
                clazzId = request.clazzId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                objectId = objectId,
                enc2 = request.captchaEnc2,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request, includeOuterAddressAndTiJiao = true),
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
        val token = when (
            val tokenRes = remoteDataSource.requestPanUploadToken(
                accountId = account.accountId,
                userAgent = account.clientUserAgent,
            )
        ) {
            is AppResult.Success -> tokenRes.data
            is AppResult.Failure -> return tokenRes
        }
        val uniqueBytes = SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(photoBytes)
        val uniqueFileName = SignPhotoPayloadHelper.buildUniquePhotoFileName(request.photoFileName)
        return remoteDataSource.uploadSignPhoto(
            accountId = account.accountId,
            uid = account.uid,
            token = token,
            fileName = uniqueFileName,
            imageBytes = uniqueBytes,
            userAgent = account.clientUserAgent,
        )
    }
}

/**
 * 二维码扫码签到策略处理器（对接 `:core:scanner` 扫描结果或跳转 URL）。
 * 外层 `latitude`/`longitude` 固定提交 `"-1"`，开启位置范围校验时通过 `location` 与 `locationResult` JSON 传坐标。
 */
class QrCodeSignActionHandler @Inject constructor(private val remoteDataSource: ChaoxingRemoteDataSource) :
    SignActionHandler {
    override val supportedTypes: Set<ChaoxingSignType> = setOf(ChaoxingSignType.QR_CODE)

    override fun validateLocalInputs(
        detail: ChaoxingActiveDetail,
        request: SignExecutionRequest,
    ): SignExecutionResult? {
        val rawQr = request.rawQrContent?.trim().orEmpty()
        val parsed = rawQr.takeIf { it.isNotEmpty() }?.let(ChaoxingQrParser::parse)
        val activityMismatch = validateQrActivityMatch(parsed?.activeId, detail.activeId)
        if (activityMismatch != null) {
            return activityMismatch
        }
        if (request.enc.isNullOrBlank()) {
            if (rawQr.isEmpty()) {
                return SignExecutionResult.RequiresExtraInput(
                    missingField = SignMissingField.QR_CODE_ENC,
                    message = "请先扫描课堂展示的签到二维码",
                )
            }
            if (parsed == null && rawQr.toHttpUrlOrNull() == null) {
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
        val resolved = when (val encRes = resolveQrPayload(account, request)) {
            is AppResult.Success -> encRes.data
            is AppResult.Failure -> return encRes.error.toSignFailure()
        } ?: return SignExecutionResult.RequiresExtraInput(
            missingField = SignMissingField.QR_CODE_ENC,
            message = "请先扫描课堂展示的签到二维码",
        )

        val precheckError = validateQrActivityMatch(resolved.activeId, detail.activeId)
            ?: ensureOptionalLocationPresent(detail, request, "该二维码签到要求位置范围校验，请先选择签到地点")
        if (precheckError != null) {
            return precheckError
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                courseId = request.courseId,
                clazzId = request.clazzId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                latitude = "-1",
                longitude = "-1",
                enc = resolved.enc,
                enc2 = request.captchaEnc2,
                vpProbability = DEFAULT_VP_PROBABILITY,
                vpStrategy = DEFAULT_VP_STRATEGY,
                validate = request.captchaValidate,
            ).withQrLocation(detail, request),
        )
    }

    private fun validateQrActivityMatch(qrActiveId: Long?, targetActiveId: Long): SignExecutionResult? =
        if (qrActiveId != null && qrActiveId > 0L && qrActiveId != targetActiveId) {
            SignExecutionResult.Rejected("扫描的二维码不属于当前签到活动，请核对后重新扫描")
        } else {
            null
        }

    private suspend fun resolveQrPayload(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
    ): AppResult<ChaoxingQrPayload?> {
        val rawQr = request.rawQrContent?.trim().orEmpty()
        val parsedDirect = rawQr.takeIf { it.isNotEmpty() }?.let(ChaoxingQrParser::parse)
        val directEnc = request.enc?.trim()?.takeIf { it.isNotEmpty() }
        if (directEnc != null) {
            return AppResult.Success(
                ChaoxingQrPayload(
                    activeId = parsedDirect?.activeId,
                    code = parsedDirect?.code,
                    enc = directEnc,
                    rawContent = rawQr,
                ),
            )
        }
        if (rawQr.isEmpty()) {
            return AppResult.Success(null)
        }
        if (parsedDirect != null) {
            return AppResult.Success(parsedDirect)
        }
        return when (
            val redirectRes = remoteDataSource.resolveQrPayload(
                accountId = account.accountId,
                rawQrContent = rawQr,
                userAgent = account.clientUserAgent,
            )
        ) {
            is AppResult.Success -> AppResult.Success(redirectRes.data)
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

        val resolvedLat = formatCoordinateSixDecimals(lat!!)
        val resolvedLng = formatCoordinateSixDecimals(lng!!)
        val resolvedAddress = request.address ?: detail.locationText.orEmpty()
        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                courseId = request.courseId,
                clazzId = request.clazzId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                latitude = resolvedLat,
                longitude = resolvedLng,
                address = resolvedAddress,
                ifTiJiao = "1",
                locationResultJson = buildLocationJson(
                    latitude = resolvedLat.toDouble(),
                    longitude = resolvedLng.toDouble(),
                    address = resolvedAddress,
                    includeMockData = true,
                ),
                vpProbability = DEFAULT_VP_PROBABILITY,
                vpStrategy = DEFAULT_VP_STRATEGY,
                enc2 = request.captchaEnc2,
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
            is AppResult.Success -> if (!checkRes.data.passed) {
                return SignExecutionResult.Rejected(
                    checkRes.data.message?.takeIf { it.isNotBlank() } ?: "手势或签到码校验未通过",
                )
            }

            is AppResult.Failure -> return checkRes.error.toSignFailure()
        }

        return submitAndMap(
            remoteDataSource = remoteDataSource,
            account = account,
            params = StuSignSubmitParams(
                activeId = detail.activeId,
                courseId = request.courseId,
                clazzId = request.clazzId,
                uid = account.uid,
                fid = account.fid,
                displayName = account.displayName,
                signCode = code,
                enc2 = request.captchaEnc2,
                validate = request.captchaValidate,
            ).withOptionalLocation(detail, request, includeOuterAddressAndTiJiao = false),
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
 * 插件化签到策略统一调度器：负责前置详情拉取、行为验证码挂起拦截、短时效预热复用与策略匹配执行。
 */
class SignStrategyDispatcher @Inject constructor(
    private val remoteDataSource: ChaoxingRemoteDataSource,
    private val handlers: Set<@JvmSuppressWildcards SignActionHandler>,
    private val timeProvider: TimeProvider,
) {
    constructor(
        remoteDataSource: ChaoxingRemoteDataSource,
        handlers: Set<@JvmSuppressWildcards SignActionHandler>,
    ) : this(remoteDataSource, handlers, TimeProvider.System)

    private val warmedEnvironments = ConcurrentHashMap<WarmUpKey, WarmedEnvironment>()
    private val inFlightWarmUps = ConcurrentHashMap<WarmUpKey, CompletableDeferred<WarmedEnvironment?>>()

    /**
     * 为指定账号提前完成活动详情校准与 `preSign` 预加载并写入短时效缓存，
     * 使动态二维码扫码触发后可以直接发起 `stuSignajax` 而无需额外等待往返；
     * 同一账号同一活动的并发预热与提交自动合并，避免重复发起 `preSign`。
     */
    suspend fun warmUpEnvironment(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail? = null,
    ) {
        val key = WarmUpKey(account.accountId, request.activeId, request.courseId)
        if (findFreshWarmUp(key) != null) {
            return
        }
        val deferred = CompletableDeferred<WarmedEnvironment?>()
        val existing = inFlightWarmUps.putIfAbsent(key, deferred)
        if (existing != null) {
            existing.await()
            return
        }
        var warmedResult: WarmedEnvironment? = null
        try {
            val usablePrefetched = prefetchedDetail?.takeIf { it.activeId == request.activeId }
            val detail = usablePrefetched ?: (
                remoteDataSource.fetchActiveDetail(
                    accountId = account.accountId,
                    activeId = request.activeId,
                    userAgent = account.clientUserAgent,
                ) as? AppResult.Success
                )?.data
            if (detail != null) {
                val resolvedRequest = request.withAccountClazzId(detail)
                val preSign = (loadPreSign(account, resolvedRequest, detail) as? AppResult.Success)?.data
                if (preSign != null) {
                    warmedResult = WarmedEnvironment(
                        detail = detail,
                        preSign = preSign,
                        usedPrefetchedDetail = usablePrefetched != null,
                        warmedAtMs = timeProvider.currentTimeMillis(),
                    )
                    warmedEnvironments[key] = warmedResult
                }
            }
        } finally {
            deferred.complete(warmedResult)
            inFlightWarmUps.remove(key, deferred)
        }
    }

    /** 清理指定账号的预热缓存（如会话刷新或终态提交完成后调用）。 */
    fun clearWarmUp(accountId: String, activeId: Long, courseId: Long) {
        warmedEnvironments.remove(WarmUpKey(accountId, activeId, courseId))
    }

    /** 只读核实账号在指定活动中是否已处于服务端已签状态，避免将本账号重复提交误判为设备码冲突。 */
    suspend fun isAccountAlreadySigned(accountId: String, activeId: Long): Boolean =
        when (val attendRes = remoteDataSource.fetchSignAttendRecord(accountId, activeId)) {
            is AppResult.Success -> attendRes.data.userStatus.isSignedSuccess
            is AppResult.Failure -> false
        }

    /**
     * 执行单账号签到：拉取该账号最新活动详情 -> 本地参数校验 -> 预加载并校验环境 -> 路由执行。
     * 若命中有效预热环境或正在进行中的预热任务，则直接复用预热结果并跳过重复往返。
     */
    suspend fun dispatch(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        prefetchedDetail: ChaoxingActiveDetail? = null,
    ): SignDispatchOutcome {
        val warmUpKey = WarmUpKey(account.accountId, request.activeId, request.courseId)
        val warmed = findFreshWarmUp(warmUpKey) ?: inFlightWarmUps[warmUpKey]?.await()
        if (warmed != null) {
            return executeWithWarmedEnvironment(account, request, warmed, warmUpKey)
        }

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

    private suspend fun executeWithWarmedEnvironment(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        warmed: WarmedEnvironment,
        warmUpKey: WarmUpKey,
    ): SignDispatchOutcome {
        val detail = warmed.detail
        val resolvedRequest = request.withAccountClazzId(detail)
        val probe = buildEnvironmentProbe(
            account = account,
            originalRequest = request,
            detail = detail,
            appliedRequest = resolvedRequest,
            usedPrefetchedDetail = warmed.usedPrefetchedDetail,
            usedWarmedPreSign = true,
        ).withPreSign(warmed.preSign)

        val handler = when (val selection = selectHandler(detail, resolvedRequest)) {
            is HandlerSelection.Rejected -> return SignDispatchOutcome(selection.result, probe)
            is HandlerSelection.Ready -> selection.handler
        }

        val environmentRejection = validatePreSignEnvironment(warmed.preSign, account, resolvedRequest, detail)
        val finalResult = environmentRejection ?: handler.execute(account, detail, resolvedRequest)
        if (shouldEvictWarmUp(finalResult)) {
            warmedEnvironments.remove(warmUpKey)
        }
        return SignDispatchOutcome(result = finalResult, environment = probe)
    }

    private suspend fun executeWithEnvironment(
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
        usedPrefetchedDetail: Boolean,
    ): SignDispatchOutcome {
        val resolvedRequest = request.withAccountClazzId(detail)
        val baseProbe = buildEnvironmentProbe(
            account = account,
            originalRequest = request,
            detail = detail,
            appliedRequest = resolvedRequest,
            usedPrefetchedDetail = usedPrefetchedDetail,
            usedWarmedPreSign = false,
        )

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

    private fun findFreshWarmUp(key: WarmUpKey): WarmedEnvironment? {
        val entry = warmedEnvironments[key] ?: return null
        val ageMs = timeProvider.currentTimeMillis() - entry.warmedAtMs
        return if (ageMs in 0L..WARM_UP_TTL_MS) {
            entry
        } else {
            warmedEnvironments.remove(key, entry)
            null
        }
    }

    private fun shouldEvictWarmUp(result: SignExecutionResult): Boolean = when (result) {
        is SignExecutionResult.Success,
        is SignExecutionResult.AlreadySigned,
        is SignExecutionResult.SessionExpired,
        -> true

        else -> false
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

    private data class WarmUpKey(val accountId: String, val activeId: Long, val courseId: Long)

    private data class WarmedEnvironment(
        val detail: ChaoxingActiveDetail,
        val preSign: ChaoxingPreSignPageInfo,
        val usedPrefetchedDetail: Boolean,
        val warmedAtMs: Long,
    )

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
    private suspend fun validatePreSignEnvironment(
        info: ChaoxingPreSignPageInfo,
        account: SignAccountIdentity,
        request: SignExecutionRequest,
        detail: ChaoxingActiveDetail,
    ): SignExecutionResult? = validatePreSignStatus(info, detail.isSignOut)
        ?: validatePreSignIdentity(info, account, request, detail)

    /**
     * 综合移动端真实页面特征（无权、已截止、`signstatus`/`primaryAttend.status`）与 PC 隐藏域判定终态；
     * 签退活动不在预加载阶段提前拦截已签，交由提交后由服务端判定。
     */
    private fun validatePreSignStatus(info: ChaoxingPreSignPageInfo, isSignOut: Boolean): SignExecutionResult? {
        if (info.hasNoPermission) {
            return SignExecutionResult.Rejected("该账号无权参与本次签到，请确认已加入当前课程班级")
        }
        if (info.activeStatus == PRE_SIGN_ACTIVITY_ENDED || info.isExpiredPage) {
            return SignExecutionResult.Rejected("签到活动已结束")
        }
        val statusHint = info.statusHint.orEmpty()
        val explicitSigned = statusHint.contains("您已签到") || statusHint.contains("已签到过了")
        val structuredSigned = info.attendStatus != null && info.attendStatus in SIGNED_PRE_SIGN_STATUSES
        if (!isSignOut && (explicitSigned || structuredSigned)) {
            return SignExecutionResult.AlreadySigned(statusHint.ifBlank { "您已签到" })
        }
        return null
    }

    private suspend fun validatePreSignIdentity(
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

    private suspend fun validatePreSignUid(
        info: ChaoxingPreSignPageInfo,
        account: SignAccountIdentity,
    ): SignExecutionResult? {
        val pagePuid = info.puid?.takeIf { it > 0L } ?: return null
        val effectiveUid = remoteDataSource.resolveEffectiveUid(account.accountId, account.uid)
        val uid = effectiveUid.toLongOrNull() ?: return null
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
        usedWarmedPreSign: Boolean,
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
        usedWarmedPreSign = usedWarmedPreSign,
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
                captchaId = ChaoxingEndpointConfig.SIGN_CAPTCHA_ID,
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
    preSignAttendStatus = info.attendStatus,
    preSignExpired = info.isExpiredPage,
    preSignNoPermission = info.hasNoPermission,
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

/**
 * 二维码叠加位置签到专用：外层 `latitude`/`longitude` 保持 `"-1"`，
 * 真实坐标与地址通过 `location` 与 `locationResult` JSON 双字段上送。
 */
private fun StuSignSubmitParams.withQrLocation(
    detail: ChaoxingActiveDetail,
    request: SignExecutionRequest,
): StuSignSubmitParams {
    val lat = request.latitude
    val lng = request.longitude
    if (!CoordinateConverter.isValidTargetCoordinate(lat, lng)) {
        return this
    }
    val formattedLat = formatCoordinateSixDecimals(lat!!).toDouble()
    val formattedLng = formatCoordinateSixDecimals(lng!!).toDouble()
    val resolvedAddress = request.address ?: detail.locationText.orEmpty()
    return copy(
        locationJson = buildLocationJson(formattedLat, formattedLng, resolvedAddress, includeMockData = false),
        locationResultJson = buildLocationJson(formattedLat, formattedLng, resolvedAddress, includeMockData = true),
    )
}

private fun StuSignSubmitParams.withOptionalLocation(
    detail: ChaoxingActiveDetail,
    request: SignExecutionRequest,
    includeOuterAddressAndTiJiao: Boolean,
): StuSignSubmitParams {
    val lat = request.latitude
    val lng = request.longitude
    if (!CoordinateConverter.isValidTargetCoordinate(lat, lng)) {
        return this
    }
    val latStr = formatCoordinateSixDecimals(lat!!)
    val lngStr = formatCoordinateSixDecimals(lng!!)
    val latValue = latStr.toDouble()
    val lngValue = lngStr.toDouble()
    val resolvedAddress = request.address ?: detail.locationText.orEmpty()
    return copy(
        latitude = latStr,
        longitude = lngStr,
        address = if (includeOuterAddressAndTiJiao) resolvedAddress else address,
        ifTiJiao = if (includeOuterAddressAndTiJiao) "1" else ifTiJiao,
        locationJson = buildLocationJson(latValue, lngValue, resolvedAddress, includeMockData = false),
        locationResultJson = buildLocationJson(latValue, lngValue, resolvedAddress, includeMockData = true),
    )
}

private fun formatCoordinateSixDecimals(value: Double): String = String.format(Locale.US, "%.6f", value)

private fun buildLocationJson(latitude: Double, longitude: Double, address: String, includeMockData: Boolean): String =
    buildJsonObject {
        put("result", 1)
        put("latitude", latitude)
        put("longitude", longitude)
        put("address", address)
        if (includeMockData) {
            putJsonObject("mockData") {
                put("strategy", MOCK_DATA_STRATEGY_NONE)
                put("probability", MOCK_DATA_PROBABILITY_NONE)
            }
        }
    }.toString()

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
