package io.github.onprs.universitytoolbox.core.byebyeocsnative

import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class OkHttpHostTransportTest {
    private lateinit var server: MockWebServer
    private lateinit var transport: OkHttpHostTransport
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        transport = OkHttpHostTransport(OkHttpClient(), json)
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `tiku channel executes single hop without following redirects and preserves multiple headers`() {
        transport.setTikuEndpointPolicy(AllowAllPolicy)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "application/json")
                .addHeader("Set-Cookie", "a=1; Path=/")
                .addHeader("Set-Cookie", "b=2; Path=/")
                .body("""{"ok":true}""")
                .build(),
        )
        val reqBody = """{"hello":"world"}""".toByteArray(Charsets.UTF_8)
        val wireReq = HostWireRequest(
            method = "POST",
            url = server.url("/v1/chat/completions").toString(),
            headers = mapOf(
                "Content-Type" to listOf("application/json"),
                "Authorization" to listOf("Bearer sk-test"),
            ),
            body = Base64.getEncoder().encodeToString(reqBody),
            timeoutMs = 5_000L,
            maxResponseBytes = 1024L,
        )
        val rawResp = transport.execute(
            channel = OkHttpHostTransport.CHANNEL_TIKU,
            hopId = "hop-1",
            requestJson = json.encodeToString(HostWireRequest.serializer(), wireReq).toByteArray(Charsets.UTF_8),
        )
        val wireResp = json.decodeFromString<HostWireResponse>(rawResp.toString(Charsets.UTF_8))
        assertEquals(200, wireResp.statusCode)
        val decodedBody = Base64.getDecoder().decode(wireResp.body).toString(Charsets.UTF_8)
        assertEquals("""{"ok":true}""", decodedBody)
        val cookies = wireResp.headers.entries
            .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
            ?.value
            .orEmpty()
        assertEquals(2, cookies.size)
    }

    @Test
    fun `channels reject plaintext http, link-local, 0_0_0_0 and ipv6 unspecified`() {
        val blockedUrls = listOf(
            OkHttpHostTransport.CHANNEL_CHAOXING to "http://mooc1.chaoxing.com/test",
            OkHttpHostTransport.CHANNEL_POCKETUNI to "http://apis.pocketuni.net/uc/school/list",
            OkHttpHostTransport.CHANNEL_POCKETUNI to "https://127.0.0.1/uc/school/list",
            OkHttpHostTransport.CHANNEL_POCKETUNI to "https://192.168.1.10/uc/school/list",
            OkHttpHostTransport.CHANNEL_TIKU to "https://169.254.169.254/latest/meta-data",
            OkHttpHostTransport.CHANNEL_CHAOXING to "https://0.0.0.0/internal",
            OkHttpHostTransport.CHANNEL_TIKU to "https://0.0.0.0:11434/api/chat",
            OkHttpHostTransport.CHANNEL_TIKU to "https://[::]:11434/api/chat",
        )
        for ((channel, url) in blockedUrls) {
            val req = HostWireRequest(method = "GET", url = url)
            try {
                transport.execute(
                    channel = channel,
                    hopId = "hop-sec",
                    requestJson = json.encodeToString(HostWireRequest.serializer(), req).toByteArray(Charsets.UTF_8),
                )
                fail("应拦截受限请求: $channel $url")
            } catch (_: IOException) {
                // expected
            }
        }
    }

    @Test
    fun `custom dns blocks rebinding to loopback or metadata while allowing vpn fake-ip`() {
        val fakeDns = Dns { host ->
            when (host) {
                "evil-meta.example.com" -> listOf(InetAddress.getByName("169.254.169.254"))
                "evil-loop.example.com" -> listOf(InetAddress.getByName("127.0.0.1"))
                "evil-lan.example.com" -> listOf(InetAddress.getByName("192.168.1.50"))
                else -> Dns.SYSTEM.lookup(host)
            }
        }
        val guarded = OkHttpHostTransport(OkHttpClient(), json, fakeDns)

        for (host in listOf("evil-meta.example.com", "evil-loop.example.com", "evil-lan.example.com")) {
            val req = HostWireRequest(method = "GET", url = "https://$host/v1/models", timeoutMs = 2_000L)
            try {
                guarded.execute(
                    channel = OkHttpHostTransport.CHANNEL_TIKU,
                    hopId = "hop-dns",
                    requestJson = json.encodeToString(HostWireRequest.serializer(), req).toByteArray(Charsets.UTF_8),
                )
                fail("应拦截 DNS 解析至受限 IP 的域名: $host")
            } catch (_: IOException) {
                // expected
            }
        }

        val fakeIp = InetAddress.getByName("198.18.0.5")
        assertTrue(OkHttpHostTransport.isFakeIpAddress(fakeIp))
        assertTrue(!OkHttpHostTransport.isPrivateNonFakeIpAddress(fakeIp))
        assertTrue(!OkHttpHostTransport.isAlwaysBlockedAddress(fakeIp))
    }

    @Test
    fun `cancel aborts an in-flight http hop promptly`() {
        transport.setTikuEndpointPolicy(AllowAllPolicy)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .headersDelay(5, TimeUnit.SECONDS)
                .body("slow")
                .build(),
        )
        val wireReq = HostWireRequest(
            method = "GET",
            url = server.url("/slow").toString(),
            timeoutMs = 15_000L,
        )
        val errRef = AtomicReference<Throwable?>(null)
        val finished = CountDownLatch(1)
        val worker = Thread {
            try {
                transport.execute(
                    channel = OkHttpHostTransport.CHANNEL_TIKU,
                    hopId = "hop-slow-1",
                    requestJson = json.encodeToString(HostWireRequest.serializer(), wireReq)
                        .toByteArray(Charsets.UTF_8),
                )
            } catch (err: IOException) {
                errRef.set(err)
            } finally {
                finished.countDown()
            }
        }
        worker.start()
        Thread.sleep(150L)
        transport.cancel("hop-slow-1")
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertNotNull(errRef.get())
    }

    @Test
    fun `bounded read caps response at maxResponseBytes plus one`() {
        transport.setTikuEndpointPolicy(AllowAllPolicy)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("0123456789ABCDEF")
                .build(),
        )
        val wireReq = HostWireRequest(
            method = "GET",
            url = server.url("/big").toString(),
            maxResponseBytes = 8L,
        )
        val rawResp = transport.execute(
            channel = OkHttpHostTransport.CHANNEL_TIKU,
            hopId = "hop-cap",
            requestJson = json.encodeToString(HostWireRequest.serializer(), wireReq).toByteArray(Charsets.UTF_8),
        )
        val wireResp = json.decodeFromString<HostWireResponse>(rawResp.toString(Charsets.UTF_8))
        val bodyBytes = Base64.getDecoder().decode(wireResp.body)
        assertEquals(9, bodyBytes.size)
    }

    @Test
    fun `same origin requests reuse pooled connection without repeating dns lookups`() {
        val dnsLookups = AtomicInteger(0)
        val countingDns = Dns { host ->
            dnsLookups.incrementAndGet()
            Dns.SYSTEM.lookup(host)
        }
        val pooledTransport = OkHttpHostTransport(OkHttpClient(), json, countingDns)
        pooledTransport.setTikuEndpointPolicy(AllowAllPolicy)
        server.enqueue(MockResponse.Builder().code(200).body("first").build())
        server.enqueue(MockResponse.Builder().code(200).body("second").build())

        for (i in 1..2) {
            val req = HostWireRequest(
                method = "GET",
                url = server.url("/reuse/$i").toString(),
                timeoutMs = 5_000L,
            )
            val rawResp = pooledTransport.execute(
                channel = OkHttpHostTransport.CHANNEL_TIKU,
                hopId = "hop-reuse-$i",
                requestJson = json.encodeToString(HostWireRequest.serializer(), req).toByteArray(Charsets.UTF_8),
            )
            val resp = json.decodeFromString<HostWireResponse>(rawResp.toString(Charsets.UTF_8))
            assertEquals(200, resp.statusCode)
        }
        assertEquals(1, dnsLookups.get())

        // 切换策略实例后值不再相等，新连接必须重新执行 DNS 校验而非复用旧连接
        pooledTransport.setTikuEndpointPolicy(TaggedAllowAllPolicy("v2"))
        server.enqueue(MockResponse.Builder().code(200).body("third").build())
        val req3 = HostWireRequest(
            method = "GET",
            url = server.url("/reuse/3").toString(),
            timeoutMs = 5_000L,
        )
        val rawResp3 = pooledTransport.execute(
            channel = OkHttpHostTransport.CHANNEL_TIKU,
            hopId = "hop-reuse-3",
            requestJson = json.encodeToString(HostWireRequest.serializer(), req3).toByteArray(Charsets.UTF_8),
        )
        assertEquals(200, json.decodeFromString<HostWireResponse>(rawResp3.toString(Charsets.UTF_8)).statusCode)
        assertEquals(2, dnsLookups.get())
    }

    private data class TaggedAllowAllPolicy(val tag: String) : TikuEndpointPolicy {
        override fun isTargetAllowed(url: HttpUrl): Boolean = true

        override fun isResolvedAddressAllowed(url: HttpUrl, address: InetAddress): Boolean = true
    }

    private object AllowAllPolicy : TikuEndpointPolicy {
        override fun isTargetAllowed(url: HttpUrl): Boolean = true

        override fun isResolvedAddressAllowed(url: HttpUrl, address: InetAddress): Boolean = true
    }
}
