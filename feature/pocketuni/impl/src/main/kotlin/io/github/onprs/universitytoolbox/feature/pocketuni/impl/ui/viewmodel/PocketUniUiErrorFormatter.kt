package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec

/**
 * 将领域错误转换为面向最终用户的多语言提示文本，隐藏底层机器码前缀。
 */
internal fun DomainError.toUiText(): PocketUniUiText {
    val (code, detail) = PocketUniNativeErrorCodec.decode(message)
    val cleanDetail = detail.trim()
    STATIC_ERROR_RES[code]?.let { return PocketUniUiText.Resource(it) }
    return when (code) {
        PocketUniNativeErrorCodec.CODE_ACCOUNT_QUOTA_EXCEEDED -> {
            val quota = cleanDetail.toIntOrNull() ?: 1
            PocketUniUiText.Resource(R.string.pocketuni_error_account_quota_exceeded, listOf(quota))
        }
        PocketUniNativeErrorCodec.CODE_UNAUTHORIZED -> {
            if (cleanDetail.isNotEmpty() && !cleanDetail.contains("please login", ignoreCase = true)) {
                PocketUniUiText.Dynamic(cleanDetail)
            } else {
                PocketUniUiText.Resource(R.string.pocketuni_error_unauthorized)
            }
        }
        PocketUniNativeErrorCodec.CODE_MOBILE_VERIFICATION -> {
            if (cleanDetail.isNotEmpty()) {
                PocketUniUiText.Dynamic(cleanDetail)
            } else {
                PocketUniUiText.Resource(R.string.pocketuni_error_mobile_verification)
            }
        }
        else -> if (cleanDetail.isNotEmpty()) {
            PocketUniUiText.Dynamic(cleanDetail)
        } else {
            PocketUniUiText.Resource(R.string.pocketuni_error_generic)
        }
    }
}

private val STATIC_ERROR_RES: Map<String, Int> = mapOf(
    PocketUniNativeErrorCodec.CODE_ACCESS_DENIED to R.string.pocketuni_error_access_denied,
    PocketUniNativeErrorCodec.CODE_LOGIN_REQUIRED to R.string.pocketuni_error_login_required,
    PocketUniNativeErrorCodec.CODE_ACCOUNT_NOT_FOUND to R.string.pocketuni_error_account_not_found,
    PocketUniNativeErrorCodec.CODE_INVALID_LOGIN_INPUT to R.string.pocketuni_error_invalid_login_input,
    PocketUniNativeErrorCodec.CODE_CREDENTIAL_ENCRYPT_FAILED to R.string.pocketuni_error_credential_encrypt_failed,
    PocketUniNativeErrorCodec.CODE_TOKEN_ENCRYPT_FAILED to R.string.pocketuni_error_token_encrypt_failed,
    PocketUniNativeErrorCodec.CODE_RATE_LIMITED to R.string.pocketuni_error_rate_limited,
    PocketUniNativeErrorCodec.CODE_TIMEOUT to R.string.pocketuni_error_timeout,
    "transport_error" to R.string.pocketuni_error_timeout,
    PocketUniNativeErrorCodec.CODE_CANCELLED to R.string.pocketuni_error_cancelled,
    PocketUniNativeErrorCodec.CODE_NATIVE_UNAVAILABLE to R.string.pocketuni_error_native_unavailable,
    PocketUniNativeErrorCodec.CODE_PROTOCOL_ERROR to R.string.pocketuni_error_protocol,
)
