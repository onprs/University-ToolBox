package io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote

import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.dispatcher.DefaultDispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountSessionInterceptor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.InMemoryAccountCookieStorage
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 超星学习通真实在线协议只读验证测试。
 * 凭据严格从项目根目录 `.env` 动态读取；未配置 `.env` 或凭据缺失时通过 `Assume.assumeTrue` 优雅跳过。
 * 严格遵守只读核查边界：仅验证登录、课程列表与活动列表协议解析，绝不提交任何课堂写入签到。
 */
@RunWith(RobolectricTestRunner::class)
class ChaoxingLiveProtocolVerificationTest {
    @Before
    fun initOkHttp() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `live read-only login courses and activities protocol verification`() = runTest {
        val env = loadDotEnvCredentials()
        val phone = env["CHAOXING_PHONE"].orEmpty().trim()
        val password = env["CHAOXING_PASSWORD"].orEmpty().trim()
        assumeTrue(
            "跳过在线协议验证：未检测到包含 CHAOXING_PHONE 与 CHAOXING_PASSWORD 的 .env 文件",
            phone.isNotEmpty() && password.isNotEmpty(),
        )

        val (cookieVault, authRemoteDataSource, remoteDataSource) = createClients()
        val loginResult = authRemoteDataSource.loginWithPassword(
            provisionalAccountId = "live_verify_session",
            accountInput = phone,
            plainPassword = password,
        )
        assertTrue("期望登录请求成功，实际: $loginResult", loginResult is AppResult.Success)
        val outcome = (loginResult as AppResult.Success).data
        assertTrue("期望登录返回 Authenticated，实际: $outcome", outcome is ChaoxingLoginOutcome.Authenticated)
        val auth = outcome as ChaoxingLoginOutcome.Authenticated

        assertTrue(
            "登录后必须完整保存 UID/_d/vc3/uf 核心认证 Cookie",
            cookieVault.hasRequiredSessionCookies(auth.accountId),
        )
        assertTrue("脱敏手机号不应包含原始号码", !auth.profile.maskedPhone.contains(phone))

        val coursesRes = remoteDataSource.fetchCourses(auth.accountId)
        assertTrue("期望课程列表拉取成功，实际: $coursesRes", coursesRes is AppResult.Success)
        val courses = (coursesRes as AppResult.Success).data
        assertTrue("验证账号至少应返回 1 门课程", courses.isNotEmpty())

        val representativeActivities = LinkedHashMap<Pair<ChaoxingSignType, ChaoxingActivityStatus>, ChaoxingActivity>()
        for (course in courses) {
            val activeRes = remoteDataSource.fetchActivities(
                accountId = auth.accountId,
                fid = auth.profile.fid,
                courseId = course.courseId,
                clazzId = course.clazzId,
                cpi = course.cpi,
                showNotStarted = true,
            )
            assertTrue(
                "课程 [${course.name}(${course.courseId})] 活动列表请求应成功，实际: $activeRes",
                activeRes is AppResult.Success,
            )
            val activities = (activeRes as AppResult.Success).data
            activities.filter { it.isSignRelated }.forEach { item ->
                val bucket = item.signType to item.activityStatus
                representativeActivities.putIfAbsent(bucket, item)
            }
        }

        // 对全量课程中收集到的每一种 (签到类型, 活动状态) 代表性样本执行只读 getPPTActiveInfo 与 getAttendInfo 验证
        verifyRepresentativeActivities(remoteDataSource, auth.accountId, representativeActivities)

        verifyQrLoginReadOnly(authRemoteDataSource)

        // 只读验证云盘上传临时令牌获取与机构学校检索接口
        val panTokenRes = remoteDataSource.requestPanUploadToken(auth.accountId)
        assertTrue("只读云盘上传令牌接口应成功，实际: $panTokenRes", panTokenRes is AppResult.Success)
        assertFalse((panTokenRes as AppResult.Success).data.isBlank())

        val schoolsRes = authRemoteDataSource.searchSchools("大学")
        assertTrue("只读学校检索接口应成功，实际: $schoolsRes", schoolsRes is AppResult.Success)
        assertTrue((schoolsRes as AppResult.Success).data.isNotEmpty())

        assertFalse(auth.accountId.isBlank())
    }

    private suspend fun verifyRepresentativeActivities(
        remoteDataSource: ChaoxingRemoteDataSource,
        accountId: String,
        samples: Map<Pair<ChaoxingSignType, ChaoxingActivityStatus>, ChaoxingActivity>,
    ) {
        for ((bucket, sample) in samples) {
            val detailRes = remoteDataSource.fetchActiveDetail(accountId, sample.activeId)
            assertTrue(
                "代表性活动 $bucket (${sample.activeId}) getPPTActiveInfo 应成功，实际: $detailRes",
                detailRes is AppResult.Success,
            )
            assertEquals(sample.activeId, (detailRes as AppResult.Success).data.activeId)

            val attendRes = remoteDataSource.fetchSignAttendRecord(accountId, sample.activeId)
            assertTrue(
                "代表性活动 $bucket (${sample.activeId}) getAttendInfo 应成功，实际: $attendRes",
                attendRes is AppResult.Success,
            )
            val attendRecord = (attendRes as AppResult.Success).data
            assertEquals(sample.activeId, attendRecord.activeId)
            assertEquals(
                "活动列表回填考勤状态应与 getAttendInfo 实测一致",
                attendRecord.userStatus,
                sample.userStatus,
            )
            if (sample.activityStatus == ChaoxingActivityStatus.ENDED) {
                assertTrue(
                    "已结束签到活动 (${sample.activeId}) 应回填真实考勤状态",
                    sample.userStatus != ChaoxingUserSignStatus.UNKNOWN,
                )
            }
        }
    }

    private suspend fun verifyQrLoginReadOnly(authRemoteDataSource: ChaoxingAuthRemoteDataSource) {
        val qrSessionRes = authRemoteDataSource.createQrLoginSession("live_verify_qr")
        assertTrue("只读扫码会话初始化应成功，实际: $qrSessionRes", qrSessionRes is AppResult.Success)
        val qrSession = (qrSessionRes as AppResult.Success).data
        val qrBytesRes = authRemoteDataSource.fetchQrImageBytes(qrSession.provisionalAccountId, qrSession.qrImageUrl)
        assertTrue("二维码图像下载应成功，实际: $qrBytesRes", qrBytesRes is AppResult.Success)
        assertTrue((qrBytesRes as AppResult.Success).data.isNotEmpty())
        val qrPollRes = authRemoteDataSource.pollQrLoginStatus(
            qrSession.provisionalAccountId,
            qrSession.uuid,
            qrSession.enc,
        )
        assertEquals(AppResult.Success(ChaoxingQrLoginStatus.Waiting), qrPollRes)
    }

    private fun createClients(): Triple<AccountCookieVault, ChaoxingAuthRemoteDataSource, ChaoxingRemoteDataSource> {
        val cookieVault = AccountCookieVault(InMemoryAccountCookieStorage())
        val okHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(NETWORK_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(NETWORK_TIMEOUT_SEC, TimeUnit.SECONDS)
            .addInterceptor(AccountSessionInterceptor(cookieVault))
            .build()
        val executor = ChaoxingHttpExecutor(okHttpClient)
        val endpointConfig = ChaoxingEndpointConfig()
        val htmlParser = ChaoxingHtmlParser()
        val authRemote = ChaoxingAuthRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpointConfig,
            dispatchers = DefaultDispatcherProvider,
        )
        val courseRemote = ChaoxingRemoteDataSource(
            executor = executor,
            cookieVault = cookieVault,
            htmlParser = htmlParser,
            endpointConfig = endpointConfig,
            dispatchers = DefaultDispatcherProvider,
        )
        return Triple(cookieVault, authRemote, courseRemote)
    }

    private fun loadDotEnvCredentials(): Map<String, String> {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(MAX_PARENT_SEARCH_DEPTH) {
            val candidate = dir?.let { File(it, ".env") }
            if (candidate != null && candidate.isFile) {
                return parseEnvFile(candidate)
            }
            dir = dir?.parentFile
        }
        return emptyMap()
    }

    private fun parseEnvFile(file: File): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        file.readLines(Charsets.UTF_8).forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) {
                return@forEach
            }
            val eqIndex = line.indexOf('=')
            if (eqIndex > 0) {
                val key = line.substring(0, eqIndex).trim()
                val value = line.substring(eqIndex + 1).trim().trim('"', '\'')
                result[key] = value
            }
        }
        return result
    }

    companion object {
        private const val NETWORK_TIMEOUT_SEC = 20L
        private const val MAX_PARENT_SEARCH_DEPTH = 6
    }
}
