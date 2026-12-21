package io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ChaoxingLoginCipherTest {
    @Test
    fun `encrypt and decrypt roundtrip preserves ascii and utf8 text`() {
        val samples = listOf(
            "13800138000",
            "Pass@2026!#%",
            "中文字符与符号_Test_123",
        )
        for (plain in samples) {
            val encrypted = ChaoxingLoginCipher.encrypt(plain)
            assertNotEquals(plain, encrypted)
            assertEquals(plain, ChaoxingLoginCipher.decrypt(encrypted))
        }
    }

    @Test
    fun `encrypt matches known AES-128-CBC PKCS5Padding vectors for official key and iv`() {
        // 已知密文向量由 OpenSSL `enc -aes-128-cbc` 以官方密钥/IV `u2oh6Vu^HWe4_AES` 独立生成
        assertEquals(
            "aEaaHGf93Nn2PBUC+Jqzf99kOIIjB9AHNYelvE+etZ0=",
            ChaoxingLoginCipher.encrypt("1234567890123456"),
        )
        assertEquals(
            "yYcVatS+4J+JGnm88UM56A==",
            ChaoxingLoginCipher.encrypt("13800138000"),
        )
        assertEquals("1234567890123456", ChaoxingLoginCipher.decrypt("aEaaHGf93Nn2PBUC+Jqzf99kOIIjB9AHNYelvE+etZ0="))
    }
}
