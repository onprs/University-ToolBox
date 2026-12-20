package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import io.github.onprs.universitytoolbox.core.common.dispatcher.IoDispatcher
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import java.io.IOException
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * 阳光跑专用 OkHttpClient 限定符（复用根连接池，独立 30 秒超时）。
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SchoolRunHttpClient

/**
 * 阳光跑后端通信协议接口，支持在单元测试中注入替身或接入 MockWebServer 验证真实请求指纹。
 */
interface SchoolRunApiClient {
    suspend fun fetchSchoolOptions(peBaseUrl: String): AppResult<List<SchoolOptionDto>>

    suspend fun whfLogin(
        whfBaseUrl: String,
        schoolCode: String,
        studentNo: String,
        password: String,
    ): AppResult<WhfLoginResult>

    suspend fun campusLogin(
        peBaseUrl: String,
        schoolNumericId: Long,
        studentNo: String,
        password: String,
    ): AppResult<CampusLoginResult>

    suspend fun getMySettings(peBaseUrl: String, campusToken: String): AppResult<SchoolRunSettingsDto>

    suspend fun getMyCampusZone(peBaseUrl: String, campusToken: String): AppResult<List<LatLngPointDto>>

    suspend fun getMyStats(peBaseUrl: String, campusToken: String): AppResult<SchoolRunStatsDto>

    suspend fun assignCheckpoints(
        peBaseUrl: String,
        campusToken: String,
        excludeGroupTags: List<String> = emptyList(),
        latitude: Double? = null,
        longitude: Double? = null,
    ): AppResult<CheckpointAssignResponseDto>

    suspend fun uploadRun(
        peBaseUrl: String,
        campusToken: String,
        payload: UploadSunshineRunPayloadDto,
    ): AppResult<UploadRunResponse>

    suspend fun getMyRecords(
        peBaseUrl: String,
        campusToken: String,
        page: Int = 0,
        size: Int = SchoolRunProtocolConstants.DEFAULT_RECORDS_PAGE_SIZE,
    ): AppResult<List<SunshineRunRecordDto>>

    suspend fun getRecord(peBaseUrl: String, campusToken: String, recordId: String): AppResult<SunshineRunRecordDto?>

    suspend fun deleteRecord(peBaseUrl: String, campusToken: String, recordId: String): AppResult<Boolean>
}

@Singleton
class OkHttpSchoolRunApiClient @Inject constructor(
    @param:SchoolRunHttpClient private val httpClient: OkHttpClient,
    private val json: Json,
    private val payloadCrypto: SunshinePayloadCrypto,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : SchoolRunApiClient {

    constructor(
        httpClient: OkHttpClient,
        json: Json,
        payloadCrypto: SunshinePayloadCrypto,
    ) : this(httpClient, json, payloadCrypto, Dispatchers.IO)

    override suspend fun fetchSchoolOptions(peBaseUrl: String): AppResult<List<SchoolOptionDto>> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/login/schoolOptions"
        return executeJson(buildRequest(url = url, method = METHOD_GET, bodyJson = null, authToken = null)) { root ->
            val dataArray = SchoolRunJsonHelper.arrayOrNull(root, FIELD_DATA) ?: return@executeJson emptyList()
            dataArray.mapNotNull { item ->
                runCatching { json.decodeFromJsonElement(SchoolOptionDto.serializer(), item) }.getOrNull()
            }
        }
    }

    override suspend fun whfLogin(
        whfBaseUrl: String,
        schoolCode: String,
        studentNo: String,
        password: String,
    ): AppResult<WhfLoginResult> {
        val url = "${normalizeBaseUrl(whfBaseUrl)}/student/account/login"
        val body = buildJsonObject {
            put("school", JsonPrimitive(schoolCode))
            put("number", JsonPrimitive(studentNo))
            put("password", JsonPrimitive(password))
        }
        val rawResult = executeJsonRaw(
            buildRequest(
                url = url,
                method = METHOD_POST,
                bodyJson = encodeObject(body),
                authToken = null,
            ),
        )
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> parseWhfLoginResponse(rawResult.data)
        }
    }

    override suspend fun campusLogin(
        peBaseUrl: String,
        schoolNumericId: Long,
        studentNo: String,
        password: String,
    ): AppResult<CampusLoginResult> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/pe/student/token"
        val body = buildJsonObject {
            put("schoolId", JsonPrimitive(schoolNumericId))
            put("studentNo", JsonPrimitive(studentNo))
            put("password", JsonPrimitive(password))
        }
        val rawResult = executeJsonRaw(
            buildRequest(
                url = url,
                method = METHOD_POST,
                bodyJson = encodeObject(body),
                authToken = null,
            ),
        )
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> parseCampusLoginResponse(rawResult.data, studentNo)
        }
    }

    override suspend fun getMySettings(peBaseUrl: String, campusToken: String): AppResult<SchoolRunSettingsDto> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/my-settings"
        return executePeObject(url = url, method = METHOD_GET, bodyJson = null, campusToken = campusToken) { data ->
            SchoolRunJsonHelper.parseSettings(data)
        }
    }

    override suspend fun getMyCampusZone(peBaseUrl: String, campusToken: String): AppResult<List<LatLngPointDto>> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/my-campus-config"
        return executePeObject(url = url, method = METHOD_GET, bodyJson = null, campusToken = campusToken) { data ->
            SchoolRunJsonHelper.parseSchoolZone(data?.get("schoolZone"))
        }
    }

    override suspend fun getMyStats(peBaseUrl: String, campusToken: String): AppResult<SchoolRunStatsDto> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/my-stats"
        return executePeObject(url = url, method = METHOD_GET, bodyJson = null, campusToken = campusToken) { data ->
            if (data == null) {
                SchoolRunStatsDto()
            } else {
                json.decodeFromJsonElement(SchoolRunStatsDto.serializer(), data)
            }
        }
    }

    override suspend fun assignCheckpoints(
        peBaseUrl: String,
        campusToken: String,
        excludeGroupTags: List<String>,
        latitude: Double?,
        longitude: Double?,
    ): AppResult<CheckpointAssignResponseDto> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/assign-checkpoints"
        val body = buildJsonObject {
            if (excludeGroupTags.isNotEmpty()) {
                put("excludeGroupTags", JsonArray(excludeGroupTags.map { JsonPrimitive(it) }))
            }
            if (latitude != null) {
                put("latitude", JsonPrimitive(latitude))
            }
            if (longitude != null) {
                put("longitude", JsonPrimitive(longitude))
            }
        }
        return executePeObject(
            url = url,
            method = METHOD_POST,
            bodyJson = encodeObject(body),
            campusToken = campusToken,
        ) { data ->
            SchoolRunJsonHelper.parseCheckpointAssign(data)
        }
    }

    override suspend fun uploadRun(
        peBaseUrl: String,
        campusToken: String,
        payload: UploadSunshineRunPayloadDto,
    ): AppResult<UploadRunResponse> = withContext(ioDispatcher) {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/upload"
        val payloadObj = encodeUploadPayload(payload)
        val envelope = payloadCrypto.seal(payloadObj)
        val envelopeJson = json.encodeToString(SealedRunEnvelope.serializer(), envelope)
        val rawResult = executeJsonRaw(
            buildRequest(
                url = url,
                method = METHOD_POST,
                bodyJson = envelopeJson,
                authToken = campusToken,
            ),
        )
        when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> {
                val root = rawResult.data
                val authError = checkUnauthorizedEnvelope(root)
                if (authError != null) {
                    AppResult.Failure(authError)
                } else {
                    val success = SchoolRunJsonHelper.booleanOrNull(root, FIELD_SUCCESS) == true
                    val message = extractErrorMessage(root).orEmpty()
                    val dataObj = SchoolRunJsonHelper.objectOrNull(root, FIELD_DATA)
                    val record = dataObj?.let {
                        runCatching { json.decodeFromJsonElement(SunshineRunRecordDto.serializer(), it) }.getOrNull()
                    }
                    AppResult.Success(UploadRunResponse(success = success, message = message, record = record))
                }
            }
        }
    }

    override suspend fun getMyRecords(
        peBaseUrl: String,
        campusToken: String,
        page: Int,
        size: Int,
    ): AppResult<List<SunshineRunRecordDto>> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/my-records?page=$page&size=$size"
        val rawResult = executeJsonRaw(
            buildRequest(url = url, method = METHOD_GET, bodyJson = null, authToken = campusToken),
        )
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> {
                val root = rawResult.data
                val failure = checkPeFailure(root)
                if (failure != null) {
                    AppResult.Failure(failure)
                } else {
                    val array = SchoolRunJsonHelper.arrayOrNull(root, FIELD_DATA)
                    val records = array?.mapNotNull { item ->
                        runCatching {
                            json.decodeFromJsonElement(SunshineRunRecordDto.serializer(), item)
                        }.getOrNull()
                    }.orEmpty()
                    AppResult.Success(records)
                }
            }
        }
    }

    override suspend fun getRecord(
        peBaseUrl: String,
        campusToken: String,
        recordId: String,
    ): AppResult<SunshineRunRecordDto?> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/records/$recordId"
        val rawResult = executeJsonRaw(
            buildRequest(url = url, method = METHOD_GET, bodyJson = null, authToken = campusToken),
        )
        return when (rawResult) {
            is AppResult.Failure -> {
                val error = rawResult.error
                if (error is DomainError.Network && error.httpCode == HTTP_NOT_FOUND) {
                    AppResult.Success(null)
                } else {
                    rawResult
                }
            }

            is AppResult.Success -> {
                val root = rawResult.data
                val authError = checkUnauthorizedEnvelope(root)
                if (authError != null) {
                    AppResult.Failure(authError)
                } else if (SchoolRunJsonHelper.booleanOrNull(root, FIELD_SUCCESS) == false) {
                    AppResult.Success(null)
                } else {
                    val dataObj = SchoolRunJsonHelper.objectOrNull(root, FIELD_DATA)
                    val record = dataObj?.let {
                        runCatching { json.decodeFromJsonElement(SunshineRunRecordDto.serializer(), it) }.getOrNull()
                    }
                    AppResult.Success(record)
                }
            }
        }
    }

    override suspend fun deleteRecord(peBaseUrl: String, campusToken: String, recordId: String): AppResult<Boolean> {
        val url = "${normalizeBaseUrl(peBaseUrl)}/sunshine-run/records/$recordId"
        val rawResult = executeJsonRaw(
            buildRequest(url = url, method = METHOD_DELETE, bodyJson = null, authToken = campusToken),
        )
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> {
                val root = rawResult.data
                val authError = checkUnauthorizedEnvelope(root)
                if (authError != null) {
                    AppResult.Failure(authError)
                } else {
                    val success = SchoolRunJsonHelper.booleanOrNull(root, FIELD_SUCCESS) == true ||
                        SchoolRunJsonHelper.intOrNull(root, FIELD_CODE) == SchoolRunProtocolConstants.HTTP_SUCCESS_CODE
                    AppResult.Success(success)
                }
            }
        }
    }

    private fun parseWhfLoginResponse(root: JsonObject): AppResult<WhfLoginResult> {
        val code = SchoolRunJsonHelper.intOrNull(root, FIELD_CODE)
        val data = SchoolRunJsonHelper.objectOrNull(root, FIELD_DATA)
        val token = SchoolRunJsonHelper.stringOrNull(data, FIELD_TOKEN)
        if (code != SchoolRunProtocolConstants.HTTP_SUCCESS_CODE || token.isNullOrBlank()) {
            val reason = extractErrorMessage(root) ?: "老平台登录失败"
            return AppResult.Failure(DomainError.Unauthorized(reason))
        }
        return AppResult.Success(
            WhfLoginResult(
                token = token,
                name = SchoolRunJsonHelper.stringOrNull(data, "name").orEmpty(),
                userId = SchoolRunJsonHelper.stringOrNull(data, "id").orEmpty(),
            ),
        )
    }

    private fun parseCampusLoginResponse(root: JsonObject, expectedStudentNo: String): AppResult<CampusLoginResult> {
        val code = SchoolRunJsonHelper.intOrNull(root, FIELD_CODE)
        val token = SchoolRunJsonHelper.stringOrNull(root, FIELD_TOKEN)
        if (code != SchoolRunProtocolConstants.HTTP_SUCCESS_CODE || token.isNullOrBlank()) {
            val reason = extractErrorMessage(root) ?: "校园跑账号登录失败"
            return AppResult.Failure(DomainError.Unauthorized(reason))
        }
        val subject = SchoolRunJwtParser.extractIdentity(token)
        if (!subject.isNullOrBlank() && subject != expectedStudentNo) {
            return AppResult.Failure(
                DomainError.Validation("登录令牌学号不匹配（令牌：$subject，期望：$expectedStudentNo）"),
            )
        }
        return AppResult.Success(CampusLoginResult(token = token, tokenSubject = subject))
    }

    private suspend fun <T> executePeObject(
        url: String,
        method: String,
        bodyJson: String?,
        campusToken: String,
        mapper: (JsonObject?) -> T,
    ): AppResult<T> {
        val rawResult = executeJsonRaw(
            buildRequest(url = url, method = method, bodyJson = bodyJson, authToken = campusToken),
        )
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> {
                val root = rawResult.data
                val failure = checkPeFailure(root)
                if (failure != null) {
                    AppResult.Failure(failure)
                } else {
                    val dataObj = SchoolRunJsonHelper.objectOrNull(root, FIELD_DATA)
                    runCatching { mapper(dataObj) }.fold(
                        onSuccess = { AppResult.Success(it) },
                        onFailure = { err ->
                            AppResult.Failure(DomainError.Unknown("解析服务端响应失败：${err.message}", err))
                        },
                    )
                }
            }
        }
    }

    private suspend fun <T> executeJson(request: Request, mapper: (JsonObject) -> T): AppResult<T> {
        val rawResult = executeJsonRaw(request)
        return when (rawResult) {
            is AppResult.Failure -> rawResult
            is AppResult.Success -> runCatching { mapper(rawResult.data) }.fold(
                onSuccess = { AppResult.Success(it) },
                onFailure = { err ->
                    AppResult.Failure(DomainError.Unknown("解析服务端响应失败：${err.message}", err))
                },
            )
        }
    }

    private suspend fun executeJsonRaw(request: Request): AppResult<JsonObject> = withContext(ioDispatcher) {
        val response = try {
            executeCallWithReadRetry(request)
        } catch (io: IOException) {
            return@withContext AppResult.Failure(
                DomainError.Network("网络请求失败：${io.message ?: "连接异常"}", cause = io),
            )
        }
        response.use { res ->
            val bodyText = res.body.string()
            if (res.code == SchoolRunProtocolConstants.HTTP_UNAUTHORIZED) {
                return@use AppResult.Failure(DomainError.Unauthorized("登录已过期，请重新登录"))
            }
            if (res.code >= HTTP_SERVER_ERROR) {
                return@use AppResult.Failure(
                    DomainError.Network("服务端响应异常 (${res.code})", httpCode = res.code),
                )
            }
            val parsed = runCatching { json.parseToJsonElement(bodyText) as? JsonObject }.getOrNull()
            if (parsed == null) {
                return@use AppResult.Failure(
                    DomainError.Network("服务端返回非 JSON 响应 (${res.code})", httpCode = res.code),
                )
            }
            if (res.code >= HTTP_CLIENT_ERROR) {
                val msg = extractErrorMessage(parsed) ?: "请求失败 (${res.code})"
                return@use AppResult.Failure(DomainError.Network(msg, httpCode = res.code))
            }
            AppResult.Success(parsed)
        }
    }

    private suspend fun executeCallWithReadRetry(request: Request): Response {
        val isIdempotentRead = request.method == METHOD_GET ||
            request.url.encodedPath.endsWith("/assign-checkpoints")
        return try {
            executeCall(request)
        } catch (firstIo: IOException) {
            if (!isIdempotentRead) throw firstIo
            executeCall(request)
        }
    }

    /**
     * 严格对齐原版 App 的 OkHttp 指纹：
     * - User-Agent 固定 `okhttp/4.12.0`
     * - 不主动发送 `Accept` 与手动 `Connection`（由 OkHttp 按 HTTP/1.1 或 HTTP/2 协议自动管理）
     * - GET/DELETE 无请求体时不带 `Content-Type`
     * - PE 鉴权请求仅携带 `Authorization: Bearer <token>` 与 `X-Sunshine-Client: enc1`，绝不混带 `X-Token`
     */
    private fun buildRequest(url: String, method: String, bodyJson: String?, authToken: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .header(SchoolRunProtocolConstants.HEADER_USER_AGENT, SchoolRunProtocolConstants.APP_USER_AGENT)

        if (!authToken.isNullOrBlank()) {
            builder.header(SchoolRunProtocolConstants.HEADER_AUTHORIZATION, "Bearer $authToken")
            builder.header(SchoolRunProtocolConstants.HEADER_CLIENT_TAG, SchoolRunProtocolConstants.CLIENT_TAG_ENC1)
        }

        val requestBody = bodyJson?.toRequestBody(JSON_UTF8_MEDIA_TYPE)
        when (method) {
            METHOD_GET -> builder.get()
            METHOD_POST -> builder.post(requestBody ?: "{}".toRequestBody(JSON_UTF8_MEDIA_TYPE))
            METHOD_DELETE -> if (requestBody != null) builder.delete(requestBody) else builder.delete()
            else -> builder.method(method, requestBody)
        }
        return builder.build()
    }

    private fun checkUnauthorizedEnvelope(root: JsonObject): DomainError.Unauthorized? {
        val code = SchoolRunJsonHelper.intOrNull(root, FIELD_CODE)
        return if (code == SchoolRunProtocolConstants.HTTP_UNAUTHORIZED) {
            DomainError.Unauthorized(extractErrorMessage(root) ?: "登录令牌已过期")
        } else {
            null
        }
    }

    private fun checkPeFailure(root: JsonObject): DomainError? {
        checkUnauthorizedEnvelope(root)?.let { return it }
        val successFlag = SchoolRunJsonHelper.booleanOrNull(root, FIELD_SUCCESS)
        val code = SchoolRunJsonHelper.intOrNull(root, FIELD_CODE)
        val failed = successFlag == false ||
            (code != null && code != SchoolRunProtocolConstants.HTTP_SUCCESS_CODE)
        return if (failed) {
            DomainError.Network(extractErrorMessage(root) ?: "服务端请求失败")
        } else {
            null
        }
    }

    private fun extractErrorMessage(root: JsonObject): String? =
        SchoolRunJsonHelper.stringOrNull(root, "message") ?: SchoolRunJsonHelper.stringOrNull(root, "msg")

    private fun encodeObject(obj: JsonObject): String = json.encodeToString(JsonObject.serializer(), obj)

    private fun encodeUploadPayload(payload: UploadSunshineRunPayloadDto): JsonObject {
        val element: JsonElement = UPLOAD_PAYLOAD_JSON.encodeToJsonElement(
            UploadSunshineRunPayloadDto.serializer(),
            payload,
        )
        return element.jsonObject
    }

    private fun normalizeBaseUrl(raw: String): String = raw.trim().trimEnd('/')

    private suspend fun executeCall(request: Request): Response {
        val call = httpClient.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (continuation.isActive) {
                            continuation.resume(response)
                        } else {
                            response.close()
                        }
                    }
                },
            )
        }
    }

    private companion object {
        const val METHOD_GET = "GET"
        const val METHOD_POST = "POST"
        const val METHOD_DELETE = "DELETE"
        const val FIELD_DATA = "data"
        const val FIELD_CODE = "code"
        const val FIELD_TOKEN = "token"
        const val FIELD_SUCCESS = "success"
        const val HTTP_CLIENT_ERROR = 400
        const val HTTP_NOT_FOUND = 404
        const val HTTP_SERVER_ERROR = 500
        val JSON_UTF8_MEDIA_TYPE = SchoolRunProtocolConstants.CONTENT_TYPE_JSON_UTF8.toMediaType()
        val UPLOAD_PAYLOAD_JSON = Json {
            encodeDefaults = true
            explicitNulls = true
        }
    }
}
