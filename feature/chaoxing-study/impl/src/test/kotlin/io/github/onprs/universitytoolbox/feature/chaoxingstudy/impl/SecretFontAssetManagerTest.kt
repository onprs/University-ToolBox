package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.byebyeocsnative.OkHttpHostTransport
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetManager
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecretFontAssetManagerTest {

    private lateinit var context: Context
    private lateinit var db: ChaoxingStudyDatabase
    private lateinit var bridge: FakeByebyeocsNativeBridge
    private lateinit var manager: SecretFontAssetManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ChaoxingStudyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bridge = FakeByebyeocsNativeBridge()
        val json = Json { ignoreUnknownKeys = true }
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, NoopCache, json, UnconfinedDispatchers)
        val prefs = StudyPreferencesRepository(db.preferenceDao())
        manager = SecretFontAssetManager(context, OkHttpClient(), gateway, prefs, UnconfinedDispatchers)
    }

    @After
    fun tearDown() {
        File(context.noBackupFilesDir, SecretFontAssetManager.ASSET_DIR_NAME).deleteRecursively()
        db.close()
    }

    @Test
    fun `download rejects non-https URL and ensureLoaded deletes corrupted local file`() = runTest {
        val httpRes = manager.downloadAndVerify("http://example.com/secretfont_reference.bin.gz")
        assertTrue(httpRes is AppResult.Failure)
        assertTrue((httpRes as AppResult.Failure).error is DomainError.Validation)

        val dir = File(context.noBackupFilesDir, SecretFontAssetManager.ASSET_DIR_NAME).apply { mkdirs() }
        val file = File(dir, "secretfont_reference.bin.gz")
        file.writeBytes("corrupted-bytes".toByteArray())

        val loadRes = manager.ensureLoadedForQuiz()
        assertTrue(loadRes is AppResult.Failure)
        assertTrue((loadRes as AppResult.Failure).error is DomainError.Security)
        assertFalse(file.exists())
        assertEquals(0, bridge.fontLoadCalls)
    }

    @Test
    fun `releaseMemoryIfLoaded skips native call when reference was never loaded`() = runTest {
        manager.releaseMemoryIfLoaded()
        assertEquals(0, bridge.fontReleaseCalls)
    }

    @Test
    fun `downloadAndVerify reuses verified local asset without network call`() = runTest {
        val sampleBytes = "verified-secretfont-payload".toByteArray()
        val expectedHash = MessageDigest.getInstance("SHA-256")
            .digest(sampleBytes)
            .joinToString(separator = "") { "%02x".format(it) }
        val networkCalls = AtomicInteger(0)
        val guardedClient = OkHttpClient.Builder()
            .addInterceptor {
                networkCalls.incrementAndGet()
                throw AssertionError("本地已有完整校验文件时不应触发网络下载")
            }
            .build()
        val json = Json { ignoreUnknownKeys = true }
        val transport = OkHttpHostTransport(OkHttpClient(), json)
        val gateway = NativeCoreGateway(bridge, transport, NoopCache, json, UnconfinedDispatchers)
        val prefs = StudyPreferencesRepository(db.preferenceDao())
        val customManager = SecretFontAssetManager(
            context = context,
            rootHttpClient = guardedClient,
            nativeGateway = gateway,
            preferencesRepository = prefs,
            dispatchers = UnconfinedDispatchers,
            expectedSha256 = expectedHash,
        )

        val dir = File(context.noBackupFilesDir, SecretFontAssetManager.ASSET_DIR_NAME).apply { mkdirs() }
        File(dir, "secretfont_reference.bin.gz").writeBytes(sampleBytes)

        val first = customManager.downloadAndVerify()
        assertTrue(first is AppResult.Success)
        assertEquals(0, networkCalls.get())
        assertEquals(1, bridge.fontLoadCalls)
        assertTrue(customManager.state.value.isStatusReady)
        assertTrue(customManager.state.value.isDownloaded)
        assertTrue(customManager.state.value.isLoadedInMemory)

        val second = customManager.downloadAndVerify()
        assertTrue(second is AppResult.Success)
        assertEquals(0, networkCalls.get())
        assertEquals(1, bridge.fontLoadCalls)
    }

    private object NoopCache : NativeHostCache {
        override fun load(key: String): ByteArray? = null

        override fun store(key: String, entryJson: ByteArray) = Unit
    }

    private object UnconfinedDispatchers : DispatcherProvider {
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val mainImmediate: CoroutineDispatcher = Dispatchers.Unconfined
    }
}
