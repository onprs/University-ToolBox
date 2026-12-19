package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import io.github.onprs.universitytoolbox.core.security.AeadCryptoEngine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 题库模型 API Key 认证加密抽象，隔离 Tink 具体实现以利纯 JVM 单元测试。
 */
interface TikuSecretCipher {
    fun encryptApiKey(modelId: String, plainApiKey: String): String

    fun decryptApiKey(modelId: String, ciphertext: String): String

    fun maskApiKey(plainApiKey: String): String
}

@Singleton
class TinkTikuSecretCipher @Inject constructor(private val aeadCryptoEngine: AeadCryptoEngine) : TikuSecretCipher {
    override fun encryptApiKey(modelId: String, plainApiKey: String): String =
        aeadCryptoEngine.encryptString(plainApiKey, associatedData = "$AAD_PREFIX$modelId")

    override fun decryptApiKey(modelId: String, ciphertext: String): String =
        aeadCryptoEngine.decryptString(ciphertext, associatedData = "$AAD_PREFIX$modelId")

    override fun maskApiKey(plainApiKey: String): String {
        val trimmed = plainApiKey.trim()
        return when {
            trimmed.isEmpty() -> ""
            trimmed.length <= SHORT_MASK_THRESHOLD -> "****"
            else -> "${trimmed.take(MASK_PREFIX_LEN)}****${trimmed.takeLast(MASK_SUFFIX_LEN)}"
        }
    }

    companion object {
        private const val AAD_PREFIX = "tiku_model_key:"
        private const val SHORT_MASK_THRESHOLD = 8
        private const val MASK_PREFIX_LEN = 3
        private const val MASK_SUFFIX_LEN = 4
    }
}
