package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

/**
 * 阳光跑后端环境预设。
 */
enum class SchoolRunBackendPreset(val key: String, val defaultPeBaseUrl: String, val defaultWhfBaseUrl: String?) {
    /** 生产环境（v1：支持先 whf 登录再换取 pe 令牌，whf 不可用时自动回退仅 pe）。 */
    V1(
        key = "v1",
        defaultPeBaseUrl = "https://xintichuang.com/pe-api",
        defaultWhfBaseUrl = "https://xintichuang.com/api",
    ),

    /** 新版后端（v2：仅使用 pe 认证与业务接口）。 */
    V2(
        key = "v2",
        defaultPeBaseUrl = "http://101.35.93.18:8080/pe-api",
        defaultWhfBaseUrl = null,
    ),

    /** 自定义后端地址。 */
    CUSTOM(
        key = "custom",
        defaultPeBaseUrl = "",
        defaultWhfBaseUrl = null,
    ),
    ;

    companion object {
        fun fromKey(raw: String?): SchoolRunBackendPreset =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: V1
    }
}

/**
 * 已解析的后端连接配置。
 */
data class SchoolRunEndpointConfig(
    val preset: SchoolRunBackendPreset,
    val peBaseUrl: String,
    val whfBaseUrl: String? = null,
) {
    val normalizedPeBaseUrl: String
        get() = peBaseUrl.trim().trimEnd('/')

    val normalizedWhfBaseUrl: String?
        get() = whfBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }

    val backendIdentityKey: String
        get() = when (preset) {
            SchoolRunBackendPreset.V1 -> SchoolRunBackendPreset.V1.key
            SchoolRunBackendPreset.V2 -> SchoolRunBackendPreset.V2.key
            SchoolRunBackendPreset.CUSTOM -> {
                val safeHost = normalizedPeBaseUrl
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    .take(MAX_CUSTOM_KEY_LENGTH)
                "custom_$safeHost"
            }
        }

    companion object {
        private const val MAX_CUSTOM_KEY_LENGTH = 48

        fun fromPreset(
            preset: SchoolRunBackendPreset,
            customPeBaseUrl: String = "",
            customWhfBaseUrl: String? = null,
        ): SchoolRunEndpointConfig = when (preset) {
            SchoolRunBackendPreset.V1 -> SchoolRunEndpointConfig(
                preset = SchoolRunBackendPreset.V1,
                peBaseUrl = SchoolRunBackendPreset.V1.defaultPeBaseUrl,
                whfBaseUrl = SchoolRunBackendPreset.V1.defaultWhfBaseUrl,
            )

            SchoolRunBackendPreset.V2 -> SchoolRunEndpointConfig(
                preset = SchoolRunBackendPreset.V2,
                peBaseUrl = SchoolRunBackendPreset.V2.defaultPeBaseUrl,
                whfBaseUrl = null,
            )

            SchoolRunBackendPreset.CUSTOM -> SchoolRunEndpointConfig(
                preset = SchoolRunBackendPreset.CUSTOM,
                peBaseUrl = customPeBaseUrl.trim().trimEnd('/'),
                whfBaseUrl = customWhfBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/**
 * 协议指纹与常量定义，保持与原版客户端请求头及加密信封规范一致。
 */
object SchoolRunProtocolConstants {
    const val APP_USER_AGENT = "okhttp/4.12.0"
    const val HEADER_USER_AGENT = "User-Agent"
    const val HEADER_CONNECTION = "Connection"
    const val CONNECTION_KEEP_ALIVE = "Keep-Alive"
    const val HEADER_AUTHORIZATION = "Authorization"
    const val HEADER_CLIENT_TAG = "X-Sunshine-Client"
    const val CLIENT_TAG_ENC1 = "enc1"
    const val CONTENT_TYPE_JSON_UTF8 = "application/json; charset=UTF-8"
    const val DEFAULT_RECORDS_PAGE_SIZE = 500
    const val HTTP_UNAUTHORIZED = 401
    const val HTTP_SUCCESS_CODE = 200
    const val RUN_MODE_ON_CAMPUS = "ON_CAMPUS"
    const val RUN_MODE_OFF_CAMPUS = "OFF_CAMPUS"
}
