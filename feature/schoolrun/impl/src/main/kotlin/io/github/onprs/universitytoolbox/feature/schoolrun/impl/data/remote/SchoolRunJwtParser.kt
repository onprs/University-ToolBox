package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * JWT 载荷摘要解析结果。
 */
data class SchoolRunJwtClaims(val subject: String?, val audience: String?, val expiresAtEpochSec: Long?) {
    val effectiveIdentity: String?
        get() = subject?.takeIf { it.isNotBlank() } ?: audience?.takeIf { it.isNotBlank() }
}

/**
 * 轻量无状态 JWT Payload 解析器，用于在换取 campus 令牌后核验学号归属，杜绝窜号。
 */
object SchoolRunJwtParser {
    private const val JWT_PARTS_MIN = 2
    private const val BASE64_PAD_MOD = 4
    private val lenientJson = Json { ignoreUnknownKeys = true }

    fun parseClaims(token: String?): SchoolRunJwtClaims? {
        if (token.isNullOrBlank()) return null
        val parts = token.split('.')
        if (parts.size < JWT_PARTS_MIN) return null
        return runCatching {
            val payloadSegment = parts[1]
            val padding = (BASE64_PAD_MOD - payloadSegment.length % BASE64_PAD_MOD) % BASE64_PAD_MOD
            val decoded = Base64.getUrlDecoder().decode(payloadSegment + "=".repeat(padding))
            val obj = lenientJson.decodeFromString(JsonObject.serializer(), String(decoded, Charsets.UTF_8))
            SchoolRunJwtClaims(
                subject = (obj["sub"] as? JsonPrimitive)?.contentOrNull,
                audience = (obj["aud"] as? JsonPrimitive)?.contentOrNull,
                expiresAtEpochSec = (obj["exp"] as? JsonPrimitive)?.longOrNull,
            )
        }.getOrNull()
    }

    fun extractIdentity(token: String?): String? = parseClaims(token)?.effectiveIdentity
}
