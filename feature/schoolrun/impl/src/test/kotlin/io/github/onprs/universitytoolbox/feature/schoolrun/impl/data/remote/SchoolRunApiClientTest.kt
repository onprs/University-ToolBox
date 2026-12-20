package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SchoolRunApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var apiClient: OkHttpSchoolRunApiClient
    private lateinit var crypto: SunshinePayloadCrypto
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        crypto = SunshinePayloadCrypto(TimeProvider { 1_760_000_000_000L })
        apiClient = OkHttpSchoolRunApiClient(
            httpClient = OkHttpClient.Builder().build(),
            json = json,
            payloadCrypto = crypto,
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `requests match official OkHttp fingerprint without Accept or X-Token leakage`() = runTest {
        val settingsJson = """
            {"success":true,"data":{"gender":"0","paceMin":3.0,"paceMax":9.0,"timeStart":"06:00","timeEnd":"00:00"}}
        """.trimIndent()
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(settingsJson)
                .build(),
        )
        val baseUrl = server.url("/pe-api").toString().trimEnd('/')

        val settingsRes = apiClient.getMySettings(baseUrl, "jwt-token-abc")
        assertTrue(settingsRes is AppResult.Success)

        val getReq = server.takeRequest()
        assertEquals("GET", getReq.method)
        assertEquals("/pe-api/sunshine-run/my-settings", getReq.target)
        assertEquals(SchoolRunProtocolConstants.APP_USER_AGENT, getReq.headers["User-Agent"])
        assertNull("不应携带 Accept 头", getReq.headers["Accept"])
        assertNull("GET 请求不应携带 Content-Type", getReq.headers["Content-Type"])
        assertNull("PE 请求不应携带 X-Token", getReq.headers["X-Token"])
        assertEquals("Bearer jwt-token-abc", getReq.headers["Authorization"])
        assertEquals("enc1", getReq.headers["X-Sunshine-Client"])
    }

    @Test
    fun `uploadRun seals payload with AES-256-GCM and sends JSON UTF-8 Content-Type`() = runTest {
        val uploadRespJson =
            """{"success":true,"message":"上传成功","data":{"id":"rec-99","studentId":"20250001",""" +
                """"totalDistance":2060.0,"totalDuration":692000,"avgPace":5.6,"valid":true}}"""
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(uploadRespJson)
                .build(),
        )
        val baseUrl = server.url("/pe-api").toString().trimEnd('/')
        val payload = UploadSunshineRunPayloadDto(
            startTime = 1_760_000_000_000L,
            endTime = 1_760_000_692_000L,
            totalDistance = 2060.0,
            totalDuration = 692_000L,
            avgPace = 5.6,
            calories = 133,
            checkPointsCount = 3,
            totalCheckPoints = 3,
            pathPoints = listOf(LatLngPointDto(36.0, 120.0)),
            valid = true,
            invalidReason = null,
        )

        val res = apiClient.uploadRun(baseUrl, "campus-token", payload)
        assertTrue(res is AppResult.Success)
        assertEquals("rec-99", (res as AppResult.Success).data.record?.id)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/pe-api/sunshine-run/upload", req.target)
        assertEquals(SchoolRunProtocolConstants.CONTENT_TYPE_JSON_UTF8, req.headers["Content-Type"])
        assertEquals("Bearer campus-token", req.headers["Authorization"])
        assertEquals("enc1", req.headers["X-Sunshine-Client"])
        assertNull(req.headers["X-Token"])

        val rawBody = req.body?.utf8().orEmpty()
        val envelope = json.decodeFromString(SealedRunEnvelope.serializer(), rawBody)
        val decrypted = crypto.open(envelope)
        assertEquals("ON_CAMPUS", decrypted["runMode"]?.jsonPrimitive?.contentOrNull)
        assertEquals("2060.0", decrypted["totalDistance"]?.jsonPrimitive?.content)
        assertTrue(decrypted.containsKey("ts"))
        assertTrue(decrypted.containsKey("nonce"))
    }

    @Test
    fun `campusLogin rejects JWT whose sub does not match expected studentNo`() = runTest {
        val foreignPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"99999999"}""".toByteArray())
        val foreignJwt = "hdr.$foreignPayload.sig"
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("""{"code":200,"token":"$foreignJwt"}""")
                .build(),
        )
        val baseUrl = server.url("/pe-api").toString().trimEnd('/')

        val res = apiClient.campusLogin(baseUrl, 2L, "20250001", "pwd")
        assertTrue(res is AppResult.Failure)
        assertTrue((res as AppResult.Failure).error is DomainError.Validation)
    }

    @Test
    fun `assignCheckpoints parses ZonePoint lat lng schoolZone alongside checkpoint latitude longitude`() = runTest {
        val assignJson =
            """{"success":true,"data":{"checkpoints":[{"id":1,"name":"北门","latitude":36.001,"longitude":120.121,""" +
                """"order":1}],"totalCheckPoints":1,"requiredDistanceMeters":2000.0,"groupKey":"g1",""" +
                """"schoolZone":[{"lat":36.0,"lng":120.12},{"lat":36.01,"lng":120.13}]}}"""
        server.enqueue(MockResponse.Builder().code(200).body(assignJson).build())
        val baseUrl = server.url("/pe-api").toString().trimEnd('/')

        val res = apiClient.assignCheckpoints(baseUrl, "campus-token")
        assertTrue(res is AppResult.Success)
        val assigned = (res as AppResult.Success).data
        assertEquals(1, assigned.checkpoints.size)
        assertEquals(2, assigned.schoolZone.size)
        assertEquals(36.0, assigned.schoolZone[0].latitude, 1e-6)
        assertEquals(120.12, assigned.schoolZone[0].longitude, 1e-6)
    }

    @Test
    fun `http 401 maps to DomainError Unauthorized`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).body("""{"code":401,"msg":"token expired"}""").build())
        val baseUrl = server.url("/pe-api").toString().trimEnd('/')

        val res = apiClient.getMyStats(baseUrl, "expired-token")
        assertTrue(res is AppResult.Failure)
        assertTrue((res as AppResult.Failure).error is DomainError.Unauthorized)
    }
}
