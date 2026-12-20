package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PocketUniNativeGateway
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListQueryDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMaterialAnswerDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniDatabase
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniSecretCipher
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccessGuard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniActivityRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniCreditRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniJoinOutcome
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniLoginOutcome
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PocketUniAccountAndActivityRepositoryTest {
    private lateinit var database: PocketUniDatabase
    private lateinit var bridge: FakePocketUniNativeBridge
    private lateinit var accountRepository: PocketUniAccountRepository
    private lateinit var activityRepository: PocketUniActivityRepository
    private lateinit var creditRepository: PocketUniCreditRepository
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, PocketUniDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()
        bridge = FakePocketUniNativeBridge()
        val testDispatcher = UnconfinedTestDispatcher()
        val dispatchers = object : DispatcherProvider {
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
            override val main: CoroutineDispatcher = testDispatcher
            override val mainImmediate: CoroutineDispatcher = testDispatcher
        }
        val gateway = PocketUniNativeGateway(
            bridge = bridge,
            hostTransport = OkHttpHostTransport(OkHttpClient(), json),
            json = json,
            dispatchers = dispatchers,
        )
        val (_, licenseCoordinator) = createTestLicenseCoordinator(LicenseTier.STANDARD, maxSubAccounts = 2)
        val governance = FakeRemoteGovernanceRepository()
        val accessGuard = PocketUniAccessGuard(licenseCoordinator, governance)
        accountRepository = PocketUniAccountRepository(
            gateway = gateway,
            accountDao = database.accountDao(),
            grabTaskDao = database.grabTaskDao(),
            grabEventDao = database.grabEventDao(),
            cipher = FakeCipher(),
            accessGuard = accessGuard,
            timeProvider = TimeProvider { 1_750_000_000_000L },
        )
        activityRepository = PocketUniActivityRepository(gateway, accountRepository)
        creditRepository = PocketUniCreditRepository(gateway, accountRepository)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `login encrypts credentials, calibrates clock, and closes temp handle on mobile verification or failure`() =
        runTest {
            bridge.invokeHandler = { method, _ ->
                when (method) {
                    "auth.login" ->
                        """{"api_version":"v1","ok":true,"data":{"token":"tok-1","sid":1001,"deadline":1800000000,""" +
                            """"baseUserInfo":{"username":"2026001","realname":"张三","collegeName":"计算机学院"}}}"""
                    "user.current" ->
                        """{"api_version":"v1","ok":true,"data":{"username":"2026001","realname":"张三",""" +
                            """"collegeName":"计算机学院","major":"软件工程"}}"""
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":125}}"""
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }
            val school = PuSchoolDto(id = 1001L, name = "示例大学", short = "sldx")
            val outcome = accountRepository.login(school, "2026001", "secret123")
            assertTrue(outcome is PocketUniLoginOutcome.Success)
            val saved = (outcome as PocketUniLoginOutcome.Success).account
            assertEquals("张三", saved.realName)
            assertEquals(PocketUniNativeGateway.DEFAULT_DEVICE, saved.device)
            assertEquals("pc", saved.device)
            assertEquals(125L, saved.clockOffsetMs)
            assertTrue(saved.encryptedPassword.startsWith("enc:"))
            assertTrue(saved.encryptedToken.startsWith("enc:"))
            val loginPayload = bridge.invokeLog.last { it.first == "auth.login" }.second
            assertTrue(loginPayload.contains("\"device\":\"pc\""))

            bridge.invokeHandler = { method, _ ->
                if (method == "auth.login") {
                    """{"api_version":"v1","ok":false,"error":{"code":"mobile_verification_required",""" +
                        """"message":"需要验证手机号","details":{"result":{"mobileLogin":""" +
                        """{"needCheck":true,"sid":1001,"username":"2026002","phone":"138****8000"}}}}}"""
                } else {
                    """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }
            val mobileOutcome = accountRepository.login(school, "2026002", "pwd")
            assertTrue(mobileOutcome is PocketUniLoginOutcome.MobileVerificationRequired)
            assertEquals("138****8000", (mobileOutcome as PocketUniLoginOutcome.MobileVerificationRequired).phone)
            assertEquals(1, bridge.closedHandles.size)

            bridge.invokeHandler = { _, _ ->
                """{"api_version":"v1","ok":false,"error":{"code":"unauthorized","message":"密码错误"}}"""
            }
            val failedOutcome = accountRepository.login(school, "2026003", "wrong")
            assertTrue(failedOutcome is PocketUniLoginOutcome.Failure)
            assertEquals(2, bridge.closedHandles.size)
        }

    @Test
    fun `cold start restores token, auto relogins on 401 including clock calibrate, and forces login for grab`() =
        runTest {
            seedPersistedAccount("acc-cold", token = "stale-tok")
            val listAttempts = AtomicInteger(0)
            val clockAttempts = AtomicInteger(0)
            bridge.invokeHandler = { method, _ ->
                when (method) {
                    "session.set", "clock.set_offset" -> """{"api_version":"v1","ok":true,"data":{}}"""
                    "auth.login" ->
                        """{"api_version":"v1","ok":true,"data":{"token":"fresh-tok","sid":1001,""" +
                            """"deadline":1900000000,"baseUserInfo":{"username":"u-cold","realname":"冷启动"}}}"""
                    "activity.list" -> if (listAttempts.incrementAndGet() == 1) {
                        """{"api_version":"v1","ok":false,"error":{"code":"unauthorized","message":"token expired"}}"""
                    } else {
                        """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":0,"total":1,""" +
                            """"page":1,"limit":20},"list":null}}"""
                    }
                    "clock.calibrate" -> if (clockAttempts.incrementAndGet() == 1) {
                        """{"api_version":"v1","ok":false,"error":{"code":"unauthorized","message":"token expired"}}"""
                    } else {
                        """{"api_version":"v1","ok":true,"data":{"offset_ms":42}}"""
                    }
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }

            // 1. 首次活动查询先通过 session.set 恢复（同时将旧库遗留的 android 归一化为 pc），遇 401 自动触发 auth.login
            val listRes = activityRepository.listActivities("acc-cold", PuActivityListQueryDto())
            assertTrue(listRes is AppResult.Success)
            assertTrue((listRes as AppResult.Success).data.list.isEmpty())
            val sessionPayload = bridge.invokeLog.last { it.first == "session.set" }.second
            assertTrue(sessionPayload.contains("\"device\":\"pc\""))
            val reloginPayload = bridge.invokeLog.last { it.first == "auth.login" }.second
            assertTrue(reloginPayload.contains("\"device\":\"pc\""))
            assertEquals(1, bridge.invokeLog.count { it.first == "auth.login" })

            // 2. 时钟校准同样走 executeAuthenticated 支持 401 重登重试
            val calRes = accountRepository.calibrateClock("acc-cold")
            assertTrue(calRes is AppResult.Success)
            assertEquals(42L, (calRes as AppResult.Success).data)
            assertEquals(2, clockAttempts.get())

            // 3. 新冷启动账号调用 requireAutoReloginCredentials=true 强制走 auth.login 注入 Go 内存凭据
            seedPersistedAccount("acc-grab", token = "valid-tok")
            bridge.invokeLog.clear()
            val ready = accountRepository.ensureSessionReady("acc-grab", requireAutoReloginCredentials = true)
            assertNotNull(ready)
            assertTrue(bridge.invokeLog.any { it.first == "auth.login" })
            assertTrue(bridge.invokeLog.none { it.first == "session.set" })
        }

    @Test
    fun `account quota rejects third account and cold start remove restores token before logout`() = runTest {
        seedPersistedAccount("acc-1", username = "u1")
        seedPersistedAccount("acc-2", username = "u2")

        val rejected = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), "u3", "pwd")
        assertTrue(rejected is PocketUniLoginOutcome.Failure)
        val err = (rejected as PocketUniLoginOutcome.Failure).error
        assertTrue(err is DomainError.Validation)
        val (code, detail) = PocketUniNativeErrorCodec.decode(err.message)
        assertEquals(PocketUniNativeErrorCodec.CODE_ACCOUNT_QUOTA_EXCEEDED, code)
        assertEquals("2", detail)

        bridge.invokeHandler = { _, _ -> """{"api_version":"v1","ok":true,"data":{}}""" }
        bridge.invokeLog.clear()
        accountRepository.removeAccount("acc-1", logoutRemote = true)
        val methods = bridge.invokeLog.map { it.first }
        assertTrue(methods.indexOf("session.set") in 0 until methods.indexOf("auth.logout"))
    }

    @Test
    fun `activity join surfaces required materials, filters deserialize cid and oid, and credits load`() = runTest {
        bridge.invokeHandler = { method, payload ->
            when (method) {
                "auth.login" ->
                    """{"api_version":"v1","ok":true,"data":{"token":"tok-2","sid":1001,"deadline":1800000000,""" +
                        """"baseUserInfo":{"username":"u1","realname":"李四"}}}"""
                "user.current" -> """{"api_version":"v1","ok":true,"data":{"username":"u1","realname":"李四"}}"""
                "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                "activity.filters" ->
                    """{"api_version":"v1","ok":true,"data":{"list":[""" +
                        """{"key":"cids","name":"院系","infoList":[{"id":0,"cid":501,"name":"计科院"},""" +
                        """{"id":0,"cid":502,"name":"经管院"}]},""" +
                        """{"key":"oids","name":"组织","infoList":[{"id":0,"oid":701,"name":"校团委"}]}]}}"""
                "activity.list" ->
                    """{"api_version":"v1","ok":true,"data":{"pageInfo":{"count":1,"total":1,"page":1,"limit":20},""" +
                        """"list":[{"id":8801,"name":"创新创业讲座","credit":0.5,"statusName":"未开始"}]}}"""
                "activity.join" -> {
                    if (payload.contains("answers")) {
                        """{"api_version":"v1","ok":true,"data":{"message":"报名成功"}}"""
                    } else {
                        """{"api_version":"v1","ok":false,"error":{"code":"materials_required",""" +
                            """"message":"需要填写报名材料","details":{"activityId":8801,""" +
                            """"fields":[{"id":11,"title":"报名理由","desc":"填写理由","type":1,"must":1}]}}}"""
                    }
                }
                "credit.overview" ->
                    """{"api_version":"v1","ok":true,"data":{"totalCredit":12.5,"activityCredit":10.0,""" +
                        """"applyCredit":2.5,"activityCount":15}}"""
                else -> """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }

        val login = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), "u1", "p1")
        val accountId = (login as PocketUniLoginOutcome.Success).account.id

        val filtersRes = activityRepository.getActivityFilters(accountId)
        assertTrue(filtersRes is AppResult.Success)
        val groups = (filtersRes as AppResult.Success).data
        assertEquals(501L, groups[0].infoList[0].effectiveIdForGroup("cids"))
        assertEquals(502L, groups[0].infoList[1].effectiveIdForGroup("cids"))
        assertEquals(701L, groups[1].infoList[0].effectiveIdForGroup("oids"))

        val listRes = activityRepository.listActivities(accountId, PuActivityListQueryDto(status = 1))
        assertTrue(listRes is AppResult.Success)
        assertEquals(1, (listRes as AppResult.Success).data.list.size)

        val firstJoin = activityRepository.joinActivity(accountId, 8801L)
        assertTrue(firstJoin is PocketUniJoinOutcome.MaterialsRequired)
        val fields = (firstJoin as PocketUniJoinOutcome.MaterialsRequired).fields
        assertEquals(1, fields.size)
        assertEquals("报名理由", fields.first().title)

        val secondJoin = activityRepository.joinActivity(
            accountId = accountId,
            activityId = 8801L,
            answers = listOf(PuMaterialAnswerDto(mid = 11L, textVal = "积极参加学习")),
        )
        assertTrue(secondJoin is PocketUniJoinOutcome.Success)
        assertEquals("报名成功", (secondJoin as PocketUniJoinOutcome.Success).message)

        val creditRes = creditRepository.getCreditOverview(accountId)
        assertTrue(creditRes is AppResult.Success)
        assertEquals(12.5, (creditRes as AppResult.Success).data.totalCredit, 0.001)

        bridge.invokeLog.clear()
        creditRepository.listCreditActivities(accountId, page = 1, moduleIds = listOf(101L, 102L))
        val creditListPayload = bridge.invokeLog.last { it.first == "credit.activities" }.second
        assertTrue(creditListPayload.contains("\"ids\":[101,102]"))
    }

    @Test
    fun `searchSchools returns empty for blank query and ranks exact or prefix matches first`() = runTest {
        bridge.invokeHandler = { method, _ ->
            if (method == "school.list") {
                """{"api_version":"v1","ok":true,"data":{"list":[""" +
                    """{"id":1,"name":"中国传媒大学","short":"cuc"},""" +
                    """{"id":2,"name":"清华大学","short":"tsinghua"},""" +
                    """{"id":3,"name":"北京清华附中","short":"qhfz"}]}}"""
            } else {
                """{"api_version":"v1","ok":true,"data":{}}"""
            }
        }
        val blankRes = accountRepository.searchSchools("   ")
        assertTrue(blankRes is AppResult.Success)
        assertTrue((blankRes as AppResult.Success).data.isEmpty())
        assertTrue(bridge.invokeLog.none { it.first == "school.list" })

        val matched = accountRepository.searchSchools("清华")
        assertTrue(matched is AppResult.Success)
        assertEquals(listOf("清华大学", "北京清华附中"), (matched as AppResult.Success).data.map { it.name })
    }

    @Test
    fun `credit name caches per account and category enrichment skips cached items and aborts on rate limit`() =
        runTest {
            var detailCalls = 0
            bridge.invokeHandler = { method, payload ->
                when (method) {
                    "auth.login" ->
                        """{"api_version":"v1","ok":true,"data":{"token":"tok-c","sid":1001,"deadline":1800000000,""" +
                            """"baseUserInfo":{"username":"uc","realname":"缓存测试","creditName":"兑换学时"}}}"""
                    "user.current" ->
                        """{"api_version":"v1","ok":true,"data":{"username":"uc",""" +
                            """"realname":"缓存测试","creditName":"兑换学时"}}"""
                    "clock.calibrate" -> """{"api_version":"v1","ok":true,"data":{"offset_ms":0}}"""
                    "activity.get" -> {
                        detailCalls++
                        if (payload.contains("902")) {
                            """{"api_version":"v1","ok":false,"error":{"code":"rate_limited",""" +
                                """"http_status":429,"message":"too many requests"}}"""
                        } else {
                            """{"api_version":"v1","ok":true,"data":{"baseInfo":{"name":"讲座",""" +
                                """"categoryId":10,"categoryName":"学术科技与创新创业"}}}"""
                        }
                    }
                    else -> """{"api_version":"v1","ok":true,"data":{}}"""
                }
            }

            val login = accountRepository.login(PuSchoolDto(id = 1001L, name = "示例大学"), "uc", "pwd")
            val accountId = (login as PocketUniLoginOutcome.Success).account.id

            // 登录阶段已写入 creditName 缓存，重复获取不再触发 user.current
            bridge.invokeLog.clear()
            assertEquals("兑换学时", accountRepository.getCreditName(accountId))
            assertEquals("兑换学时", activityRepository.getCreditName(accountId))
            assertTrue(bridge.invokeLog.none { it.first == "user.current" })

            // 首次补全 901 后缓存命中；二次传入 901 及无分类活动 908 探测后缓存，遇到 429 限流中止后续请求
            activityRepository.enrichActivityCategories(accountId, listOf(901L))
            assertEquals(1, detailCalls)
            assertEquals(
                "学术科技与创新创业",
                activityRepository.categoryCache.snapshotForAccount(accountId)[901L]?.displayLabel,
            )

            val rateLimitedIds = listOf(901L, 902L, 903L, 904L, 905L, 906L, 907L)
            detailCalls = 0
            activityRepository.enrichActivityCategories(accountId, rateLimitedIds)
            assertTrue(detailCalls in 1..4)

            // 移除账号后同步清理该账号分类缓存
            accountRepository.removeAccount(accountId, logoutRemote = false)
            assertTrue(activityRepository.categoryCache.snapshotForAccount(accountId).isEmpty())
            assertTrue(activityRepository.categoryCache.getCategoryOrder(accountId).isEmpty())
        }

    private suspend fun seedPersistedAccount(id: String, username: String = "u-$id", token: String = "tok-$id") {
        database.accountDao().upsert(
            PocketUniAccountEntity(
                id = id,
                schoolId = 1001L,
                schoolName = "示例大学",
                username = username,
                realName = "学生-$username",
                collegeName = "计算机学院",
                major = "软件工程",
                className = "软工2301",
                avatarUrl = "",
                device = "android",
                encryptedPassword = "enc:pwd",
                encryptedToken = "enc:$token",
                tokenDeadline = 1_850_000_000L,
                clockOffsetMs = 15L,
                isSelected = true,
                updatedAtMs = 1_750_000_000_000L,
            ),
        )
    }

    private class FakeCipher : PocketUniSecretCipher {
        override fun encryptPassword(accountId: String, plainPassword: String): String = "enc:$plainPassword"

        override fun decryptPassword(accountId: String, ciphertext: String): String = ciphertext.removePrefix("enc:")

        override fun encryptToken(accountId: String, plainToken: String): String = "enc:$plainToken"

        override fun decryptToken(accountId: String, ciphertext: String): String = ciphertext.removePrefix("enc:")
    }
}
