package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * 阳光跑密文上报信封结构。
 */
@Serializable
data class SealedRunEnvelope(val enc: Int = ENVELOPE_VERSION, val iv: String, val data: String) {
    companion object {
        const val ENVELOPE_VERSION = 1
    }
}

/**
 * 阳光跑上传载荷加密器（AES-256-GCM，12 字节随机 IV，128 位 Tag，自动附带 `ts` 与 `nonce`）。
 */
@Singleton
class SunshinePayloadCrypto(
    private val keyBytes: ByteArray,
    private val timeProvider: TimeProvider,
    private val randomBytesProvider: (Int) -> ByteArray,
    private val nonceProvider: () -> String,
    private val compactJson: Json,
) {
    @Inject
    constructor(timeProvider: TimeProvider) : this(
        keyBytes = hexToBytes(DEFAULT_KEY_HEX),
        timeProvider = timeProvider,
        randomBytesProvider = { size ->
            ByteArray(size).also { SecureRandom().nextBytes(it) }
        },
        nonceProvider = { UUID.randomUUID().toString() },
        compactJson = DEFAULT_COMPACT_JSON,
    )

    /**
     * 向明文 JSON 对象注入 `ts` 与 `nonce` 并加密为密文信封。
     */
    fun seal(payload: JsonObject): SealedRunEnvelope {
        val enriched = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put(FIELD_TIMESTAMP, JsonPrimitive(timeProvider.currentTimeMillis()))
            put(FIELD_NONCE, JsonPrimitive(nonceProvider()))
        }
        val plainBytes = compactJson.encodeToString(JsonObject.serializer(), enriched).toByteArray(Charsets.UTF_8)
        val iv = randomBytesProvider(GCM_IV_LENGTH_BYTES)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(keyBytes, KEY_ALGORITHM),
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv),
        )
        val cipherBytes = cipher.doFinal(plainBytes)
        val encoder = Base64.getEncoder()
        return SealedRunEnvelope(
            enc = SealedRunEnvelope.ENVELOPE_VERSION,
            iv = encoder.encodeToString(iv),
            data = encoder.encodeToString(cipherBytes),
        )
    }

    /**
     * 解密密文信封并返回明文 JSON 对象，用于本地校验与单元测试闭环验证。
     */
    fun open(envelope: SealedRunEnvelope): JsonObject {
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(envelope.iv)
        val cipherBytes = decoder.decode(envelope.data)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, KEY_ALGORITHM),
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv),
        )
        val plainText = String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        return compactJson.decodeFromString(JsonObject.serializer(), plainText)
    }

    companion object {
        const val DEFAULT_KEY_HEX = "35479e49d6377833976c3d8494de2584858cd328e35dddf7f4cef6446fd7b2c8"
        private const val KEY_ALGORITHM = "AES"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val HEX_RADIX = 16
        private const val FIELD_TIMESTAMP = "ts"
        private const val FIELD_NONCE = "nonce"

        private val DEFAULT_COMPACT_JSON = Json {
            encodeDefaults = true
            explicitNulls = true
        }

        internal fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            require(clean.length % 2 == 0) { "十六进制密钥长度必须为偶数" }
            return ByteArray(clean.length / 2) { index ->
                val start = index * 2
                clean.substring(start, start + 2).toInt(HEX_RADIX).toByte()
            }
        }
    }
}
