package io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local

import io.github.onprs.universitytoolbox.core.security.AeadCryptoEngine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 第二课堂账号密码与会话令牌认证加密抽象，便于纯 JVM 单元测试注入替身。
 */
interface PocketUniSecretCipher {
    fun encryptPassword(accountId: String, plainPassword: String): String

    fun decryptPassword(accountId: String, ciphertext: String): String

    fun encryptToken(accountId: String, plainToken: String): String

    fun decryptToken(accountId: String, ciphertext: String): String
}

@Singleton
class TinkPocketUniSecretCipher @Inject constructor(private val aeadCryptoEngine: AeadCryptoEngine) :
    PocketUniSecretCipher {
    override fun encryptPassword(accountId: String, plainPassword: String): String =
        aeadCryptoEngine.encryptString(plainPassword, associatedData = "$PASSWORD_AAD_PREFIX$accountId")

    override fun decryptPassword(accountId: String, ciphertext: String): String =
        aeadCryptoEngine.decryptString(ciphertext, associatedData = "$PASSWORD_AAD_PREFIX$accountId")

    override fun encryptToken(accountId: String, plainToken: String): String =
        aeadCryptoEngine.encryptString(plainToken, associatedData = "$TOKEN_AAD_PREFIX$accountId")

    override fun decryptToken(accountId: String, ciphertext: String): String =
        aeadCryptoEngine.decryptString(ciphertext, associatedData = "$TOKEN_AAD_PREFIX$accountId")

    private companion object {
        const val PASSWORD_AAD_PREFIX = "pocketuni_pwd:"
        const val TOKEN_AAD_PREFIX = "pocketuni_token:"
    }
}
