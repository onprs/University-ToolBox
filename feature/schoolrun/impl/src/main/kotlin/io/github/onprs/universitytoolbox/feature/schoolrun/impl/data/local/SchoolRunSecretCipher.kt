package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local

import io.github.onprs.universitytoolbox.core.security.AeadCryptoEngine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 模拟校园跑账号密码与认证令牌加密抽象，便于纯 JVM 单元测试注入替身。
 */
interface SchoolRunSecretCipher {
    fun encryptPassword(accountId: String, plainPassword: String): String

    fun decryptPassword(accountId: String, ciphertext: String): String

    fun encryptToken(accountId: String, tokenKind: String, plainToken: String): String

    fun decryptToken(accountId: String, tokenKind: String, ciphertext: String): String
}

@Singleton
class TinkSchoolRunSecretCipher @Inject constructor(private val aeadCryptoEngine: AeadCryptoEngine) :
    SchoolRunSecretCipher {
    override fun encryptPassword(accountId: String, plainPassword: String): String =
        aeadCryptoEngine.encryptString(plainPassword, associatedData = "$PASSWORD_AAD_PREFIX$accountId")

    override fun decryptPassword(accountId: String, ciphertext: String): String =
        aeadCryptoEngine.decryptString(ciphertext, associatedData = "$PASSWORD_AAD_PREFIX$accountId")

    override fun encryptToken(accountId: String, tokenKind: String, plainToken: String): String =
        aeadCryptoEngine.encryptString(plainToken, associatedData = "$TOKEN_AAD_PREFIX$tokenKind:$accountId")

    override fun decryptToken(accountId: String, tokenKind: String, ciphertext: String): String =
        aeadCryptoEngine.decryptString(ciphertext, associatedData = "$TOKEN_AAD_PREFIX$tokenKind:$accountId")

    private companion object {
        const val PASSWORD_AAD_PREFIX = "schoolrun_pwd:"
        const val TOKEN_AAD_PREFIX = "schoolrun_token:"
    }
}
