package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SunshinePayloadCryptoTest {

    @Test
    fun `seal encrypts payload with AES-256-GCM 12-byte IV and injects ts and nonce`() {
        val crypto = SunshinePayloadCrypto(
            keyBytes = SunshinePayloadCrypto.hexToBytes(SunshinePayloadCrypto.DEFAULT_KEY_HEX),
            timeProvider = TimeProvider { 1_760_000_000_123L },
            randomBytesProvider = { size -> ByteArray(size) { (it + 1).toByte() } },
            nonceProvider = { "fixed-nonce-uuid" },
            compactJson = Json { encodeDefaults = true },
        )
        val plain = buildJsonObject {
            put("totalDistance", JsonPrimitive(2060.5))
            put("valid", JsonPrimitive(true))
            put("runMode", JsonPrimitive("ON_CAMPUS"))
        }

        val envelope = crypto.seal(plain)
        assertEquals(1, envelope.enc)
        assertEquals(12, Base64.getDecoder().decode(envelope.iv).size)

        val opened = crypto.open(envelope)
        assertEquals(2060.5, opened["totalDistance"]?.jsonPrimitive?.content?.toDouble() ?: 0.0, 1e-6)
        assertEquals(true, opened["valid"]?.jsonPrimitive?.content?.toBoolean())
        assertEquals("ON_CAMPUS", opened["runMode"]?.jsonPrimitive?.contentOrNull)
        assertEquals(1_760_000_000_123L, opened["ts"]?.jsonPrimitive?.long)
        assertEquals("fixed-nonce-uuid", opened["nonce"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `default constructor generates distinct IV and ciphertext across invocations`() {
        val crypto = SunshinePayloadCrypto(TimeProvider { 1_760_000_000_000L })
        val payload = buildJsonObject { put("k", JsonPrimitive("v")) }
        val first = crypto.seal(payload)
        val second = crypto.seal(payload)

        assertNotEquals(first.iv, second.iv)
        assertNotEquals(first.data, second.data)
    }

    @Test
    fun `jwt parser extracts sub aud exp and ignores malformed tokens`() {
        val payloadJson = """{"sub":"202511071109","aud":"2878","exp":1900000000}"""
        val encodedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray())
        val token = "eyJhbGciOiJIUzUxMiJ9.$encodedPayload.sig"

        val claims = SchoolRunJwtParser.parseClaims(token)
        assertEquals("202511071109", claims?.subject)
        assertEquals("2878", claims?.audience)
        assertEquals(1_900_000_000L, claims?.expiresAtEpochSec)
        assertEquals("202511071109", SchoolRunJwtParser.extractIdentity(token))

        val audOnlyPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"aud":"2878"}""".toByteArray())
        assertEquals("2878", SchoolRunJwtParser.extractIdentity("hdr.$audOnlyPayload.sig"))
        assertNull(SchoolRunJwtParser.parseClaims("not-a-jwt"))
        assertNull(SchoolRunJwtParser.parseClaims(null))
    }
}
