package io.github.onprs.universitytoolbox.core.byebyeocsnative

import io.github.onprs.universitytoolbox.core.network.RootHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 题库通道的动态地址与 DNS 解析结果访问策略判定器。
 */
interface TikuEndpointPolicy {
    fun isTargetAllowed(url: HttpUrl): Boolean

    fun isResolvedAddressAllowed(url: HttpUrl, address: InetAddress): Boolean = when {
        OkHttpHostTransport.isAlwaysBlockedAddress(address) -> false
        OkHttpHostTransport.isFakeIpAddress(address) -> url.isHttps
        address.isLoopbackAddress -> isTargetAllowed(url) && OkHttpHostTransport.isLoopbackLiteral(url.host)
        OkHttpHostTransport.isPrivateNonFakeIpAddress(address) ->
            url.isHttps && isTargetAllowed(url) && OkHttpHostTransport.isPrivateLiteral(url.host)
        else -> url.isHttps
    }
}

/**
 * 与 Go `protocol.HTTPRequest` 严格对齐的单跳请求线缆模型（`body` 为标准 Base64 编码）。
 */
@Serializable
data class HostWireRequest(
    val method: String,
    val url: String,
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String? = null,
    @SerialName("follow_redirects")
    val followRedirects: Boolean = false,
    @SerialName("max_redirects")
    val maxRedirects: Int = 0,
    @SerialName("timeout_ms")
    val timeoutMs: Long = 0L,
    @SerialName("max_response_bytes")
    val maxResponseBytes: Long = 0L,
)

/**
 * 与 Go `protocol.HTTPResponse` 严格对齐的单跳响应线缆模型（`body` 为标准 Base64 编码）。
 */
@Serializable
data class HostWireResponse(
    @SerialName("status_code")
    val statusCode: Int,
    @SerialName("final_url")
    val finalUrl: String = "",
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String? = null,
)

/**
 * 统一宿主 OkHttp 单跳传输器：
 * - 复用 `@RootHttpClient` 连接池与系统根证书/代理/VPN 网络栈；
 * - 强制关闭自动重定向且不挂载 CookieJar（重定向与 Cookie 隔离轮换由 Go 内核统一控制）；
 * - 在 URL 字面量校验与自定义 DNS 解析两层均严格阻断 `0.0.0.0`/`::`、链路本地、多播及未授权回环/私网 SSRF，
 *   同时兼容 Android VPN TUN Fake-IP（`198.18.0.0/15`）；
 * - 按 `hopId` 登记在途 [Call]，配合 Go 上下文取消实时中断底层网络请求。
 */
@Singleton
class OkHttpHostTransport internal constructor(
    rootHttpClient: OkHttpClient,
    private val json: Json,
    private val dnsDelegate: Dns,
) : NativeHostTransport {

    @Inject
    constructor(@RootHttpClient rootHttpClient: OkHttpClient, json: Json) : this(
        rootHttpClient = rootHttpClient,
        json = json,
        dnsDelegate = Dns.SYSTEM,
    )

    private val baseClient: OkHttpClient = rootHttpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    private val chaoxingGuardedDns: Dns = Dns { hostname ->
        val resolved = dnsDelegate.lookup(hostname)
        val blocked = resolved.firstOrNull { addr -> !isChaoxingResolvedIpAllowed(addr) }
        if (blocked != null) {
            throw UnknownHostException("目标域名解析到受限地址，已阻断访问")
        }
        resolved
    }

    private val chaoxingBaseClient: OkHttpClient = baseClient.newBuilder()
        .dns(chaoxingGuardedDns)
        .build()

    private val tikuPolicyRef = AtomicReference<TikuEndpointPolicy>(DefaultTikuEndpointPolicy)
    private val inFlightCalls = ConcurrentHashMap<String, Call>()
    private val earlyCancelledHops = ConcurrentHashMap.newKeySet<String>()

    fun setTikuEndpointPolicy(policy: TikuEndpointPolicy) {
        tikuPolicyRef.set(policy)
    }

    fun currentTikuEndpointPolicy(): TikuEndpointPolicy = tikuPolicyRef.get()

    override fun cancel(hopId: String) {
        if (hopId.isBlank()) return
        earlyCancelledHops.add(hopId)
        inFlightCalls.remove(hopId)?.cancel()
        if (earlyCancelledHops.size > MAX_EARLY_CANCEL_CACHE) {
            earlyCancelledHops.clear()
        }
    }

    override fun execute(channel: String, hopId: String, requestJson: ByteArray): ByteArray {
        val wireReq = json.decodeFromString<HostWireRequest>(requestJson.toString(Charsets.UTF_8))
        val parsedUrl = wireReq.url.toHttpUrlOrNull()
            ?: throw IOException("无效的上游请求地址")
        val tikuPolicy = tikuPolicyRef.get()

        enforceChannelSecurity(channel, parsedUrl, tikuPolicy)
        val request = buildOkHttpRequest(wireReq, parsedUrl)
        val timeoutMs = wireReq.timeoutMs.takeIf { it > 0L } ?: DEFAULT_TIMEOUT_MS
        val callClient = buildCallClient(channel, parsedUrl, timeoutMs, tikuPolicy)

        val call = callClient.newCall(request)
        val trackKey = hopId.takeIf { it.isNotBlank() }
        if (trackKey != null) {
            inFlightCalls[trackKey] = call
            if (earlyCancelledHops.remove(trackKey)) {
                inFlightCalls.remove(trackKey)
                call.cancel()
                throw IOException("请求已取消")
            }
        }
        return try {
            val maxBytes = resolveReadLimit(channel, wireReq.maxResponseBytes)
            executeBoundedCall(call, maxBytes)
        } finally {
            if (trackKey != null) {
                inFlightCalls.remove(trackKey, call)
                earlyCancelledHops.remove(trackKey)
            }
        }
    }

    private fun executeBoundedCall(call: Call, maxBytes: Long): ByteArray {
        val wireResp = call.execute().use { response ->
            val bodyBytes = readBoundedBytes(response.body.byteStream(), maxBytes)
            val encodedBody = if (bodyBytes.isNotEmpty()) {
                Base64.getEncoder().encodeToString(bodyBytes)
            } else {
                null
            }
            HostWireResponse(
                statusCode = response.code,
                finalUrl = response.request.url.toString(),
                headers = response.headers.toMultimap(),
                body = encodedBody,
            )
        }
        return json.encodeToString(wireResp).toByteArray(Charsets.UTF_8)
    }

    private fun buildCallClient(
        channel: String,
        targetUrl: HttpUrl,
        timeoutMs: Long,
        tikuPolicy: TikuEndpointPolicy,
    ): OkHttpClient {
        val builder = when (channel) {
            CHANNEL_CHAOXING, CHANNEL_POCKETUNI -> chaoxingBaseClient.newBuilder()
            CHANNEL_TIKU -> baseClient.newBuilder().dns(
                TikuGuardedDns(
                    dnsDelegate = dnsDelegate,
                    policy = tikuPolicy,
                    originUrl = targetUrl.originOnly(),
                ),
            )
            else -> baseClient.newBuilder().dns(
                Dns { throw UnknownHostException("未知的宿主传输通道，已阻断访问") },
            )
        }
        return builder
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun isChaoxingResolvedIpAllowed(address: InetAddress): Boolean {
        if (isAlwaysBlockedAddress(address)) return false
        return isFakeIpAddress(address) || (!address.isLoopbackAddress && !isPrivateNonFakeIpAddress(address))
    }

    private fun HttpUrl.originOnly(): HttpUrl = newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()

    /**
     * 按 `(dnsDelegate, policy, originUrl)` 判定值相等，使 OkHttp 连接池在同源同策略下可安全复用连接。
     */
    private class TikuGuardedDns(
        private val dnsDelegate: Dns,
        private val policy: TikuEndpointPolicy,
        private val originUrl: HttpUrl,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val resolved = dnsDelegate.lookup(hostname)
            val blocked = resolved.firstOrNull { addr ->
                isAlwaysBlockedAddress(addr) || !policy.isResolvedAddressAllowed(originUrl, addr)
            }
            if (blocked != null) {
                throw UnknownHostException("目标域名解析到受限地址，已阻断访问")
            }
            return resolved
        }

        override fun equals(other: Any?): Boolean = other is TikuGuardedDns &&
            dnsDelegate == other.dnsDelegate &&
            policy == other.policy &&
            originUrl == other.originUrl

        override fun hashCode(): Int {
            var result = dnsDelegate.hashCode()
            result = HASH_PRIME * result + policy.hashCode()
            result = HASH_PRIME * result + originUrl.hashCode()
            return result
        }
    }

    private fun enforceChannelSecurity(channel: String, url: HttpUrl, tikuPolicy: TikuEndpointPolicy) {
        val host = url.host.lowercase()
        val rejectionReason: String? = when {
            isAlwaysBlockedLiteral(host) -> "已拦截受保护的本地/未指定或链路本地地址"
            channel == CHANNEL_CHAOXING -> validateStrictPublicHttpsChannel("学习通通道", url, host)
            channel == CHANNEL_POCKETUNI -> validateStrictPublicHttpsChannel("第二课堂通道", url, host)
            channel == CHANNEL_TIKU -> validateTikuChannel(url, tikuPolicy)
            else -> "未知的宿主传输通道: $channel"
        }
        if (rejectionReason != null) {
            throw IOException(rejectionReason)
        }
    }

    private fun validateStrictPublicHttpsChannel(channelLabel: String, url: HttpUrl, host: String): String? = when {
        !url.isHttps -> "${channelLabel}仅允许 HTTPS 请求"
        isLoopbackLiteral(host) || isPrivateLiteral(host) -> "${channelLabel}拒绝回环或私网地址"
        else -> null
    }

    private fun validateTikuChannel(url: HttpUrl, tikuPolicy: TikuEndpointPolicy): String? =
        if (!tikuPolicy.isTargetAllowed(url)) {
            "当前题库端点地址不符合安全策略（非 HTTPS 仅允许已授权的本机回环服务，局域网私网需使用 HTTPS）"
        } else {
            null
        }

    private fun buildOkHttpRequest(wireReq: HostWireRequest, url: HttpUrl): Request {
        val method = wireReq.method.trim().uppercase().ifEmpty { "GET" }
        val rawBody = wireReq.body?.takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) }
        val contentType = wireReq.headers.entries
            .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.firstOrNull()
            ?.toMediaTypeOrNull()

        val builder = Request.Builder().url(url)
        for ((name, values) in wireReq.headers) {
            if (name.equals("Host", ignoreCase = true) || name.equals("Content-Length", ignoreCase = true)) {
                continue
            }
            for (value in values) {
                builder.addHeader(name, value)
            }
        }

        val requiresBody = method == "POST" || method == "PUT" || method == "PATCH"
        val requestBody = when {
            rawBody != null -> rawBody.toRequestBody(contentType)
            requiresBody -> ByteArray(0).toRequestBody(contentType)
            else -> null
        }
        builder.method(method, requestBody)
        return builder.build()
    }

    private fun resolveReadLimit(channel: String, requestedLimit: Long): Long {
        val hardCap = when (channel) {
            CHANNEL_CHAOXING, CHANNEL_POCKETUNI -> MAX_CHAOXING_RESPONSE_BYTES
            CHANNEL_TIKU -> MAX_TIKU_RESPONSE_BYTES
            else -> MAX_TIKU_RESPONSE_BYTES
        }
        return if (requestedLimit in 1L..hardCap) requestedLimit + 1L else hardCap + 1L
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(IO_BUFFER_SIZE)
        var total = 0L
        while (total < maxBytes) {
            val toRead = minOf(buffer.size.toLong(), maxBytes - total).toInt()
            val n = stream.read(buffer, 0, toRead)
            if (n <= 0) break
            out.write(buffer, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    companion object {
        const val CHANNEL_CHAOXING = "chaoxing"
        const val CHANNEL_TIKU = "tiku"
        const val CHANNEL_POCKETUNI = "pocketuni"

        private const val DEFAULT_TIMEOUT_MS = 90_000L
        private const val MAX_CHAOXING_RESPONSE_BYTES = 12L * 1024L * 1024L
        private const val MAX_TIKU_RESPONSE_BYTES = 8L * 1024L * 1024L
        private const val IO_BUFFER_SIZE = 16 * 1024
        private const val MAX_EARLY_CANCEL_CACHE = 256
        private const val HASH_PRIME = 31

        private const val IPV4_BYTE_LEN = 4
        private const val IPV6_BYTE_LEN = 16
        private const val BYTE_MASK = 0xFF
        private const val ULA_MASK = 0xFE
        private const val ULA_PREFIX = 0xFC
        private const val FAKE_IP_OCTET_0 = 198
        private const val FAKE_IP_OCTET_1_MASK = 0xFE
        private const val FAKE_IP_OCTET_1_VAL = 18
        private const val CGNAT_OCTET_0 = 100
        private const val CGNAT_OCTET_1_MASK = 0xC0
        private const val CGNAT_OCTET_1_VAL = 64

        val DefaultTikuEndpointPolicy = object : TikuEndpointPolicy {
            override fun isTargetAllowed(url: HttpUrl): Boolean {
                val host = url.host.lowercase()
                return when {
                    isAlwaysBlockedLiteral(host) -> false
                    url.isHttps -> !isLoopbackLiteral(host) && !isPrivateLiteral(host)
                    else -> false
                }
            }
        }

        fun isAlwaysBlockedAddress(addr: InetAddress): Boolean =
            addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || isZeroPrefixIpv4(addr)

        fun isFakeIpAddress(addr: InetAddress): Boolean {
            val bytes = addr.address
            return bytes.size == IPV4_BYTE_LEN &&
                (bytes[0].toInt() and BYTE_MASK) == FAKE_IP_OCTET_0 &&
                (bytes[1].toInt() and FAKE_IP_OCTET_1_MASK) == FAKE_IP_OCTET_1_VAL
        }

        fun isPrivateNonFakeIpAddress(addr: InetAddress): Boolean {
            if (isFakeIpAddress(addr)) return false
            return addr.isSiteLocalAddress || isUniqueLocalIpv6(addr) || isCarrierGradeNat(addr)
        }

        fun isAlwaysBlockedLiteral(host: String): Boolean {
            val cleaned = host.lowercase().removePrefix("[").removeSuffix("]")
            if (cleaned == "0.0.0.0" || cleaned == "::") return true
            val ip = parseIpLiteralOrNull(cleaned) ?: return false
            return isAlwaysBlockedAddress(ip)
        }

        fun isCleartextLoopbackLiteral(host: String): Boolean {
            val normalized = host.lowercase()
            return normalized == "localhost" || normalized == "127.0.0.1"
        }

        fun isLoopbackLiteral(host: String): Boolean {
            val normalized = host.lowercase()
            if (normalized == "localhost" || normalized == "::1" || normalized == "[::1]") return true
            val ip = parseIpLiteralOrNull(normalized) ?: return false
            return ip.isLoopbackAddress
        }

        fun isPrivateLiteral(host: String): Boolean {
            val ip = parseIpLiteralOrNull(host.lowercase()) ?: return false
            return isPrivateNonFakeIpAddress(ip)
        }

        fun isLinkLocalLiteral(host: String): Boolean {
            val ip = parseIpLiteralOrNull(host.lowercase()) ?: return false
            return ip.isLinkLocalAddress
        }

        private fun parseIpLiteralOrNull(host: String): InetAddress? {
            val cleaned = host.removePrefix("[").removeSuffix("]")
            val isIpv4Literal = cleaned.all { it.isDigit() || it == '.' } && cleaned.contains('.')
            val isIpv6Literal = cleaned.contains(':')
            if (!isIpv4Literal && !isIpv6Literal) return null
            return runCatching { InetAddress.getByName(cleaned) }.getOrNull()
        }

        private fun isZeroPrefixIpv4(addr: InetAddress): Boolean {
            val bytes = addr.address
            return bytes.size == IPV4_BYTE_LEN && (bytes[0].toInt() and BYTE_MASK) == 0
        }

        private fun isUniqueLocalIpv6(addr: InetAddress): Boolean {
            val bytes = addr.address
            return bytes.size == IPV6_BYTE_LEN && (bytes[0].toInt() and ULA_MASK) == ULA_PREFIX
        }

        private fun isCarrierGradeNat(addr: InetAddress): Boolean {
            val bytes = addr.address
            return bytes.size == IPV4_BYTE_LEN &&
                (bytes[0].toInt() and BYTE_MASK) == CGNAT_OCTET_0 &&
                (bytes[1].toInt() and CGNAT_OCTET_1_MASK) == CGNAT_OCTET_1_VAL
        }
    }
}
