package io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote

import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountContext
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

data class ChaoxingSignCodeCheckResult(val passed: Boolean, val message: String? = null)

/**
 * `stuSignajax` 统一表单提交参数。
 */
data class StuSignSubmitParams(
    val activeId: Long,
    val courseId: Long = 0L,
    val clazzId: Long = 0L,
    val uid: String,
    val fid: String,
    val displayName: String = "",
    val latitude: String = "-1",
    val longitude: String = "-1",
    val address: String? = null,
    val ifTiJiao: String? = null,
    val locationJson: String? = null,
    val locationResultJson: String? = null,
    val vpProbability: String? = null,
    val vpStrategy: String? = null,
    val enc: String? = null,
    val enc2: String? = null,
    val signCode: String? = null,
    val objectId: String? = null,
    val validate: String? = null,
    val deviceCode: String? = null,
    val clientUserAgent: String? = null,
    val refererUrl: String? = null,
)

/**
 * 超星课程列表、活动列表与签到协议远程数据源（防腐层核心）。
 * 所有需鉴权请求均通过 [AccountContext] Request Tag 强制绑定独立账号分区，避免 Cookie 串号。
 */
@Singleton
class ChaoxingRemoteDataSource @Inject constructor(
    private val executor: ChaoxingHttpExecutor,
    private val cookieVault: AccountCookieVault,
    private val htmlParser: ChaoxingHtmlParser,
    private val endpointConfig: ChaoxingEndpointConfig,
    private val dispatchers: DispatcherProvider,
) {
    private val endedAttendStatusCache = ConcurrentHashMap<String, ChaoxingUserSignStatus>()

    /** 拉取指定账号的课程列表（优先移动端 JSON API，异常时自动降级新版 Web HTML 解析）。 */
    suspend fun fetchCourses(accountId: String): AppResult<List<ChaoxingCourse>> {
        return withContext(dispatchers.io) {
            val jsonUrl = endpointConfig.backClazzDataUrl.toHttpUrl().newBuilder()
                .addQueryParameter("view", "json")
                .addQueryParameter("rss", "1")
                .build()
            val request = Request.Builder()
                .url(jsonUrl)
                .header(ChaoxingHttpExecutor.HEADER_USER_AGENT, ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT)
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("登录会话已过期，请重新登录"))
            }
            val dto = ChaoxingProtocolParsers.parseBackClazzData(response.body)
            if (dto != null) {
                if (dto.result == 0 || dto.status == false) {
                    val message = dto.errorMsg ?: dto.msg ?: "请重新登录"
                    return@withContext AppResult.Failure(DomainError.Unauthorized(message))
                }
                if (dto.result == 1) {
                    return@withContext AppResult.Success(ChaoxingDomainMapper.toCourses(dto))
                }
            }
            fetchCoursesFromWebHtml(accountId)
        }
    }

    /** 拉取课程下的活动列表，并自动识别 302 登录重定向与字段多态。 */
    suspend fun fetchActivities(
        accountId: String,
        fid: String,
        courseId: Long,
        clazzId: Long,
        cpi: Long,
        showNotStarted: Boolean = false,
    ): AppResult<List<ChaoxingActivity>> = withContext(dispatchers.io) {
        val url = endpointConfig.activeListUrl.toHttpUrl().newBuilder()
            .addQueryParameter("fid", fid.ifBlank { "0" })
            .addQueryParameter("courseId", courseId.toString())
            .addQueryParameter("classId", clazzId.toString())
            .addQueryParameter("cpi", cpi.toString())
            .addQueryParameter("showNotStartedActive", if (showNotStarted) "1" else "0")
            .build()

        val request = Request.Builder()
            .url(url)
            .header(ChaoxingHttpExecutor.HEADER_USER_AGENT, ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT)
            .tag(AccountContext::class.java, AccountContext(accountId))
            .get()
            .build()

        val response = when (val result = executor.executeText(request)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> return@withContext result
        }
        if (executor.isSessionExpiredResponse(response)) {
            return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
        }

        val dto = ChaoxingProtocolParsers.parseActiveList(response.body)
            ?: return@withContext AppResult.Failure(DomainError.Network("活动列表响应解析失败"))

        if (dto.result != 1) {
            val err = dto.errorMsg ?: dto.msg ?: "获取活动列表失败"
            return@withContext if (err.contains("登录")) {
                AppResult.Failure(DomainError.Unauthorized(err))
            } else {
                AppResult.Failure(DomainError.Network(err, httpCode = response.code))
            }
        }

        val baseItems = dto.data?.activeList.orEmpty().map { item ->
            ChaoxingDomainMapper.toActivity(item, courseId = courseId, clazzId = clazzId)
        }
        val enrichedItems = enrichSignActivitiesAttendStatus(accountId, baseItems)
        AppResult.Success(enrichedItems)
    }

    /** 只读查询单次签到活动中当前学生的真实考勤状态与设备记录（`/v2/apis/sign/getAttendInfo`）。 */
    suspend fun fetchSignAttendRecord(accountId: String, activeId: Long): AppResult<ChaoxingAttendRecord> =
        withContext(dispatchers.io) {
            val url = endpointConfig.getAttendInfoUrl.toHttpUrl().newBuilder()
                .addQueryParameter("activeId", activeId.toString())
                .build()
            val request = Request.Builder()
                .url(url)
                .header(ChaoxingHttpExecutor.HEADER_USER_AGENT, ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT)
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }
            val dto = ChaoxingProtocolParsers.parseAttendInfo(response.body)
                ?: return@withContext AppResult.Failure(DomainError.Network("考勤状态解析失败"))
            val data = dto.data
            if (dto.result != 1 || data == null) {
                val err = dto.errorMsg ?: dto.msg ?: "获取考勤状态失败"
                return@withContext if (err.contains("登录")) {
                    AppResult.Failure(DomainError.Unauthorized(err))
                } else {
                    AppResult.Failure(DomainError.Network(err, httpCode = response.code))
                }
            }
            AppResult.Success(ChaoxingDomainMapper.toAttendRecord(data, fallbackActiveId = activeId))
        }

    private suspend fun enrichSignActivitiesAttendStatus(
        accountId: String,
        activities: List<ChaoxingActivity>,
    ): List<ChaoxingActivity> = coroutineScope {
        val semaphore = Semaphore(ATTEND_INFO_CONCURRENCY)
        activities.map { activity ->
            if (!activity.isSignRelated) {
                async { activity }
            } else {
                val cacheKey = attendCacheKey(accountId, activity.activeId)
                val cachedEnded = if (activity.activityStatus == ChaoxingActivityStatus.ENDED) {
                    endedAttendStatusCache[cacheKey]
                } else {
                    null
                }
                if (cachedEnded != null) {
                    async { activity.copy(userStatus = cachedEnded) }
                } else {
                    async {
                        val resolved = semaphore.withPermit {
                            runCatching {
                                val attendRes = fetchSignAttendRecord(accountId, activity.activeId)
                                (attendRes as? AppResult.Success)?.data?.userStatus
                            }.getOrNull()
                        }
                        if (resolved != null) {
                            if (activity.activityStatus == ChaoxingActivityStatus.ENDED &&
                                resolved != ChaoxingUserSignStatus.UNKNOWN
                            ) {
                                endedAttendStatusCache[cacheKey] = resolved
                            }
                            activity.copy(userStatus = resolved)
                        } else {
                            activity
                        }
                    }
                }
            }
        }.awaitAll()
    }

    /** 拉取单次签到活动的详细配置（使用 `getPPTActiveInfo` 实测有效端点）。 */
    suspend fun fetchActiveDetail(
        accountId: String,
        activeId: Long,
        userAgent: String? = null,
    ): AppResult<ChaoxingActiveDetail> {
        return withContext(dispatchers.io) {
            val url = endpointConfig.getPptActiveInfoUrl.toHttpUrl().newBuilder()
                .addQueryParameter("activeId", activeId.toString())
                .build()

            val request = Request.Builder()
                .url(url)
                .header(
                    ChaoxingHttpExecutor.HEADER_USER_AGENT,
                    userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
                )
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }

            val dto = ChaoxingProtocolParsers.parsePptActiveInfo(response.body)
                ?: return@withContext AppResult.Failure(DomainError.Network("签到详情解析失败"))

            if (dto.result != 1 || dto.data == null) {
                val err = dto.errorMsg ?: dto.msg ?: "获取签到详情失败"
                return@withContext if (err.contains("登录")) {
                    AppResult.Failure(DomainError.Unauthorized(err))
                } else {
                    AppResult.Failure(DomainError.Network(err, httpCode = response.code))
                }
            }
            AppResult.Success(ChaoxingDomainMapper.toActiveDetail(dto.data))
        }
    }

    /** 构造移动端 H5 `newsign/preSign` 页面地址，同时作为后续 `stuSignajax` 的 `Referer`。 */
    fun buildPreSignUrl(courseId: Long, clazzId: Long, activeId: Long, uid: String): HttpUrl =
        endpointConfig.newSignPreSignUrl.toHttpUrl().newBuilder()
            .addQueryParameter("courseId", courseId.toString())
            .addQueryParameter("classId", clazzId.toString())
            .addQueryParameter("activePrimaryId", activeId.toString())
            .addQueryParameter("general", "1")
            .addQueryParameter("sys", "1")
            .addQueryParameter("ls", "1")
            .addQueryParameter("appType", ChaoxingEndpointConfig.DEFAULT_APP_TYPE)
            .addQueryParameter("tid", "")
            .addQueryParameter("uid", uid)
            .addQueryParameter("ut", "s")
            .addQueryParameter("isTeacherViewOpen", "0")
            .build()

    /**
     * 预加载 H5 签到上下文页面。
     * 必须与后续 `stuSignajax` 使用同一账号客户端指纹，否则服务端会判定签到环境不符。
     */
    suspend fun preSign(
        accountId: String,
        courseId: Long,
        clazzId: Long,
        activeId: Long,
        uid: String,
        userAgent: String? = null,
    ): AppResult<ChaoxingPreSignPageInfo> = withContext(dispatchers.io) {
        val effectiveUid = resolveEffectiveUid(accountId, uid)
        val url = buildPreSignUrl(courseId = courseId, clazzId = clazzId, activeId = activeId, uid = effectiveUid)

        val request = Request.Builder()
            .url(url)
            .header(
                ChaoxingHttpExecutor.HEADER_USER_AGENT,
                userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
            )
            .tag(AccountContext::class.java, AccountContext(accountId))
            .get()
            .build()

        val response = when (val result = executor.executeText(request)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> return@withContext result
        }
        if (executor.isSessionExpiredResponse(response)) {
            return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
        }
        if (response.code !in HTTP_SUCCESS_MIN..HTTP_SUCCESS_MAX) {
            return@withContext AppResult.Failure(
                DomainError.Network("预加载签到页失败 (${response.code})", httpCode = response.code),
            )
        }
        AppResult.Success(htmlParser.parsePreSignHtml(response.body))
    }

    /** 校验手势或数字签到码前置接口，并保留服务端错误次数与锁定提示。 */
    suspend fun checkSignCode(
        accountId: String,
        activeId: Long,
        signCode: String,
        userAgent: String? = null,
    ): AppResult<ChaoxingSignCodeCheckResult> {
        return withContext(dispatchers.io) {
            val url = endpointConfig.checkSignCodeUrl.toHttpUrl().newBuilder()
                .addQueryParameter("activeId", activeId.toString())
                .addQueryParameter("signCode", signCode)
                .build()
            val request = Request.Builder()
                .url(url)
                .header(
                    ChaoxingHttpExecutor.HEADER_USER_AGENT,
                    userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
                )
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()
            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }
            val dto = ChaoxingProtocolParsers.parseCheckSignCode(response.body)
                ?: return@withContext AppResult.Failure(DomainError.Network("签到码校验响应解析失败"))
            val msg = dto.errorMsg?.takeIf { it.isNotBlank() } ?: dto.msg?.takeIf { it.isNotBlank() }
            AppResult.Success(ChaoxingSignCodeCheckResult(passed = dto.result == 1, message = msg))
        }
    }

    /** 获取拍照签到云盘上传临时令牌 `_token`。 */
    suspend fun requestPanUploadToken(accountId: String, userAgent: String? = null): AppResult<String> =
        withContext(dispatchers.io) {
            val request = Request.Builder()
                .url(endpointConfig.panUserValidUrl)
                .header(
                    ChaoxingHttpExecutor.HEADER_USER_AGENT,
                    userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
                )
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }
            val dto = ChaoxingProtocolParsers.parsePanUserValid(response.body)
                ?: return@withContext AppResult.Failure(DomainError.Network("云盘令牌响应解析失败"))

            val token = dto.token
            if (!dto.result || token.isNullOrBlank()) {
                val errMsg = dto.msg.orEmpty().ifBlank { "获取云盘上传令牌失败" }
                return@withContext if (isPanAuthFailure(dto.code, dto.newCode, errMsg)) {
                    AppResult.Failure(DomainError.Unauthorized(errMsg))
                } else {
                    AppResult.Failure(DomainError.Network(errMsg))
                }
            }
            AppResult.Success(token)
        }

    /** 上传拍照签到图片至超星云盘并返回 `objectId`。 */
    suspend fun uploadSignPhoto(
        accountId: String,
        uid: String,
        token: String,
        fileName: String,
        imageBytes: ByteArray,
        userAgent: String? = null,
    ): AppResult<String> = withContext(dispatchers.io) {
        val effectiveUid = resolveEffectiveUid(accountId, uid)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("puid", effectiveUid)
            .addFormDataPart("_token", token)
            .addFormDataPart(
                "file",
                fileName.ifBlank { DEFAULT_PHOTO_FILENAME },
                imageBytes.toRequestBody(MEDIA_TYPE_IMAGE_JPEG),
            )
            .build()

        val pAuthToken = cookieVault.getAllCookies(accountId)
            .firstOrNull { it.name.equals("p_auth_token", ignoreCase = true) }
            ?.value

        val request = Request.Builder()
            .url(endpointConfig.panUploadUrl)
            .header(
                ChaoxingHttpExecutor.HEADER_USER_AGENT,
                userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
            )
            .apply {
                if (!pAuthToken.isNullOrBlank()) {
                    header(ChaoxingHttpExecutor.HEADER_P_AUTH_TOKEN, pAuthToken)
                }
            }
            .tag(AccountContext::class.java, AccountContext(accountId))
            .post(body)
            .build()

        val response = when (val result = executor.executeText(request)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> return@withContext result
        }
        if (executor.isSessionExpiredResponse(response)) {
            return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
        }
        val dto = ChaoxingProtocolParsers.parsePanUpload(response.body)
            ?: return@withContext AppResult.Failure(DomainError.Network("照片上传响应解析失败"))

        val objectId = dto.objectId ?: dto.data?.objectId
        if (!dto.result || objectId.isNullOrBlank()) {
            val errMsg = dto.msg.orEmpty().ifBlank { "照片上传失败" }
            return@withContext if (isPanAuthFailure(dto.code, dto.newCode, errMsg)) {
                AppResult.Failure(DomainError.Unauthorized(errMsg))
            } else {
                AppResult.Failure(DomainError.Network(errMsg))
            }
        }
        AppResult.Success(objectId)
    }

    private fun isPanAuthFailure(code: Int?, newCode: Int?, message: String): Boolean =
        newCode == PAN_AUTH_EXPIRED_NEW_CODE ||
            newCode == PAN_AUTH_NO_PERMISSION_NEW_CODE ||
            code == PAN_AUTH_EXPIRED_CODE ||
            code == PAN_AUTH_FORBIDDEN_CODE ||
            message.contains("token", ignoreCase = true) ||
            message.contains("illegal", ignoreCase = true) ||
            message.contains("非法") ||
            message.contains("不被允许访问") ||
            message.contains("登录") ||
            message.contains("权限")

    /** 以标准表单 `POST` 提交签到或签退请求至 `/pptSign/stuSignajax`。 */
    suspend fun submitStuSignAjax(accountId: String, params: StuSignSubmitParams): AppResult<ChaoxingSignRawOutcome> {
        return withContext(dispatchers.io) {
            val effectiveUid = resolveEffectiveUid(accountId, params.uid)
            val effectiveParams = if (effectiveUid == params.uid) params else params.copy(uid = effectiveUid)
            val userAgent = effectiveParams.clientUserAgent?.takeIf { it.isNotBlank() }
                ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT
            val formBody = buildStuSignFormBody(effectiveParams, userAgent)
            val referer = effectiveParams.refererUrl?.takeIf { it.isNotBlank() }
                ?: buildPreSignUrl(
                    courseId = effectiveParams.courseId,
                    clazzId = effectiveParams.clazzId,
                    activeId = effectiveParams.activeId,
                    uid = effectiveParams.uid,
                ).toString()

            val request = Request.Builder()
                .url(endpointConfig.stuSignAjaxUrl)
                .header(ChaoxingHttpExecutor.HEADER_USER_AGENT, userAgent)
                .header(ChaoxingHttpExecutor.HEADER_REFERER, referer)
                .header(ChaoxingHttpExecutor.HEADER_ORIGIN, endpointConfig.mobilelearnOrigin)
                .header(ChaoxingHttpExecutor.HEADER_X_REQUESTED_WITH, ChaoxingHttpExecutor.X_REQUESTED_WITH_AJAX)
                .tag(AccountContext::class.java, AccountContext(accountId))
                .post(Utf8FormRequestBody(formBody))
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }
            val parsedOutcome = ChaoxingSignResponseParser.parse(response.body)
            if (parsedOutcome is ChaoxingSignRawOutcome.Success ||
                parsedOutcome is ChaoxingSignRawOutcome.AlreadySigned
            ) {
                endedAttendStatusCache.remove(attendCacheKey(accountId, params.activeId))
            }
            AppResult.Success(parsedOutcome)
        }
    }

    private fun buildStuSignFormBody(params: StuSignSubmitParams, userAgent: String): FormBody {
        val builder = FormBody.Builder()
        params.enc?.let { builder.add("enc", it) }
        builder.add("name", params.displayName)
        params.address?.let { builder.add("address", it) }
        builder.add("activeId", params.activeId.toString())
        if (params.courseId > 0L) {
            builder.add("courseId", params.courseId.toString())
        }
        builder.add("uid", params.uid)
        builder.add("clientip", "")
        builder.add("useragent", userAgent)
        params.locationJson?.let { builder.add("location", it) }
        builder.add("latitude", params.latitude)
        builder.add("longitude", params.longitude)
        builder.add("fid", params.fid)
        builder.add("appType", ChaoxingEndpointConfig.DEFAULT_APP_TYPE)
        params.ifTiJiao?.let { builder.add("ifTiJiao", it) }
        params.signCode?.let { builder.add("signCode", it) }
        params.objectId?.let { builder.add("objectId", it) }
        params.deviceCode?.takeIf { it.isNotBlank() }?.let { builder.add("deviceCode", it) }
        params.vpProbability?.let { builder.add("vpProbability", it) }
        params.vpStrategy?.let { builder.add("vpStrategy", it) }
        params.enc2?.takeIf { it.isNotBlank() }?.let { builder.add("enc2", it) }
        params.validate?.takeIf { it.isNotBlank() }?.let { builder.add("validate", it) }
        params.locationResultJson?.let { builder.add("locationResult", it) }
        return builder.build()
    }

    /** 只读查询已签活动在服务端记录的真实设备码与客户端 UA，用于同步统一设备码与客户端指纹。 */
    suspend fun fetchSignRecordDeviceInfo(accountId: String, activeId: Long): Pair<String?, String?>? {
        val record = (fetchSignAttendRecord(accountId, activeId) as? AppResult.Success)?.data ?: return null
        if (!record.userStatus.isSignedSuccess) {
            return null
        }
        val deviceCode = record.deviceCode?.takeIf { it.isNotBlank() }
        val userAgent = record.userAgent?.takeIf { it.isNotBlank() }
        if (deviceCode == null && userAgent == null) {
            return null
        }
        return deviceCode to userAgent
    }

    /** 解析课堂签到二维码内容；若为跳转短链且缺 `enc` 则追踪一次重定向提取 `rcode`。 */
    suspend fun resolveQrPayload(
        accountId: String,
        rawQrContent: String,
        userAgent: String? = null,
    ): AppResult<ChaoxingQrPayload> {
        return withContext(dispatchers.io) {
            val direct = ChaoxingQrParser.parse(rawQrContent)
            if (direct != null) {
                return@withContext AppResult.Success(direct)
            }
            val parsedUrl = rawQrContent.trim().toHttpUrlOrNull()
                ?: return@withContext AppResult.Failure(DomainError.Validation("无法识别的签到二维码内容"))

            val request = Request.Builder()
                .url(parsedUrl)
                .header(
                    ChaoxingHttpExecutor.HEADER_USER_AGENT,
                    userAgent?.takeIf { it.isNotBlank() } ?: ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT,
                )
                .tag(AccountContext::class.java, AccountContext(accountId))
                .get()
                .build()

            val response = when (val result = executor.executeText(request)) {
                is AppResult.Success -> result.data
                is AppResult.Failure -> return@withContext result
            }
            if (executor.isSessionExpiredResponse(response)) {
                return@withContext AppResult.Failure(DomainError.Unauthorized("会话已过期，请重新登录"))
            }
            val location = response.locationHeader.orEmpty()
            val redirected = ChaoxingQrParser.parse(location)
            if (redirected != null) {
                AppResult.Success(redirected)
            } else {
                AppResult.Failure(DomainError.Validation("二维码缺少有效签到参数"))
            }
        }
    }

    private suspend fun fetchCoursesFromWebHtml(accountId: String): AppResult<List<ChaoxingCourse>> {
        val htmlUrl = endpointConfig.courseListDataUrl.toHttpUrl().newBuilder()
            .addQueryParameter("courseType", "1")
            .addQueryParameter("courseFolderId", "0")
            .addQueryParameter("query", "")
            .addQueryParameter("superstarClass", "0")
            .build()

        val htmlRequest = Request.Builder()
            .url(htmlUrl)
            .header(ChaoxingHttpExecutor.HEADER_USER_AGENT, ChaoxingEndpointConfig.MOBILE_WEB_USER_AGENT)
            .header(ChaoxingHttpExecutor.HEADER_REFERER, endpointConfig.visitInteractionUrl)
            .tag(AccountContext::class.java, AccountContext(accountId))
            .get()
            .build()

        val response = when (val result = executor.executeText(htmlRequest)) {
            is AppResult.Success -> result.data
            is AppResult.Failure -> return result
        }
        if (executor.isSessionExpiredResponse(response)) {
            return AppResult.Failure(DomainError.Unauthorized("登录会话已过期，请重新登录"))
        }
        return AppResult.Success(htmlParser.parseCourseListHtml(response.body))
    }

    internal suspend fun resolveEffectiveUid(accountId: String, fallbackUid: String): String {
        val cookieUid = cookieVault.getAllCookies(accountId)
            .firstOrNull { cookie ->
                cookie.name.equals("UID", ignoreCase = true) || cookie.name == "_uid"
            }
            ?.value
            ?.trim()
            ?.takeIf { value -> value.toLongOrNull()?.let { it > 0L } == true }
        return cookieUid ?: fallbackUid
    }

    private fun attendCacheKey(accountId: String, activeId: Long): String = "$accountId:$activeId"

    companion object {
        private const val ATTEND_INFO_CONCURRENCY = 6
        private const val HTTP_SUCCESS_MIN = 200
        private const val HTTP_SUCCESS_MAX = 299
        private const val PAN_AUTH_EXPIRED_NEW_CODE = 200013
        private const val PAN_AUTH_NO_PERMISSION_NEW_CODE = 200007
        private const val PAN_AUTH_EXPIRED_CODE = -10
        private const val PAN_AUTH_FORBIDDEN_CODE = -4
        private const val DEFAULT_PHOTO_FILENAME = "sign_photo.jpg"
        private val MEDIA_TYPE_IMAGE_JPEG = "image/jpeg".toMediaType()
    }
}

/** 显式附带 `charset=UTF-8` 的表单请求体包装，与超星 H5 AJAX 提交头保持一致。 */
private class Utf8FormRequestBody(private val delegate: FormBody) : RequestBody() {
    override fun contentType(): MediaType = MEDIA_TYPE_FORM_UTF8

    override fun contentLength(): Long = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) {
        delegate.writeTo(sink)
    }

    companion object {
        private val MEDIA_TYPE_FORM_UTF8 = "application/x-www-form-urlencoded; charset=UTF-8".toMediaType()
    }
}
