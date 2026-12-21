package io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.screen

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import io.github.onprs.universitytoolbox.core.common.dispatcher.DefaultDispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import io.github.onprs.universitytoolbox.core.designsystem.theme.UniversityToolboxTheme
import io.github.onprs.universitytoolbox.core.license.api.LicenseCoordinator
import io.github.onprs.universitytoolbox.core.license.api.LicenseEngine
import io.github.onprs.universitytoolbox.core.license.api.LicenseEntitlement
import io.github.onprs.universitytoolbox.core.license.api.LicenseState
import io.github.onprs.universitytoolbox.core.license.api.LicenseTier
import io.github.onprs.universitytoolbox.core.scanner.BarcodeScanResult
import io.github.onprs.universitytoolbox.core.scanner.BarcodeScanner
import io.github.onprs.universitytoolbox.feature.chaoxing.api.ChaoxingNavKey
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingAccountEntity
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.local.ChaoxingDatabase
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingEndpointConfig
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHtmlParser
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingHttpExecutor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.remote.ChaoxingRemoteDataSource
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountCookieVault
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.AccountSessionInterceptor
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.data.session.InMemoryAccountCookieStorage
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.ChaoxingAccountManager
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.coordinator.MultiAccountSignCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.ChaoxingLocationService
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.GeoPoint
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.location.ResolvedPlace
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.ChaoxingRateLimitCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.JitterStrategy
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.ratelimit.TokenBucketRateLimiter
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.PhotoSignActionHandler
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignExecutionResult
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignPhotoPayloadHelper
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignStrategyDispatcher
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.viewmodel.ChaoxingSignExecutionViewModel
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.regex.Pattern
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 运行在真实 Android 模拟器/真机 ART、MediaStore 与系统 Photo Picker 环境中的拍照签到全链路插桩测试。
 */
@RunWith(AndroidJUnit4::class)
class ChaoxingPhotoSignInstrumentedTest {
    @Test
    fun decodesRealMediaStoreJpegExifAndTransparentPngOnAndroidRuntime() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val insertedUris = ArrayList<Uri>()
        try {
            val hiResUri = insertMediaStoreImage(
                context = context,
                displayName = "cx_inst_hires_${System.currentTimeMillis()}.jpg",
                mimeType = "image/jpeg",
                width = 2800,
                height = 2100,
                color = Color.rgb(40, 120, 220),
                isPng = false,
            )
            insertedUris += hiResUri

            val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val probeBmp = context.contentResolver.openInputStream(hiResUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, probe)
            }
            assertNull("Android 真机/模拟器中 inJustDecodeBounds=true 必须返回 null", probeBmp)
            assertEquals(2800, probe.outWidth)
            assertEquals(2100, probe.outHeight)

            val hiResResult = SignPhotoImageProcessor.decodeAndCompressDetailed(context, hiResUri)
            assertTrue("真实 MediaStore 大图必须解码成功，实际: $hiResResult", hiResResult is SignPhotoDecodeResult.Success)
            val hiResSuccess = hiResResult as SignPhotoDecodeResult.Success
            val maxEdge = maxOf(hiResSuccess.width, hiResSuccess.height)
            assertEquals(SignPhotoImageProcessor.MAX_UPLOAD_DIMENSION_PX, maxEdge)
            val preview = SignPhotoImageProcessor.decodePreviewBitmap(hiResSuccess.bytes)
            assertNotNull(preview)
            preview!!.recycle()

            val exifUri = insertMediaStoreExifRotatedJpeg(
                context = context,
                displayName = "cx_inst_exif_${System.currentTimeMillis()}.jpg",
            )
            insertedUris += exifUri
            val exifResult = SignPhotoImageProcessor.decodeAndCompressDetailed(context, exifUri)
            assertTrue("带 EXIF 旋转的 MediaStore 照片必须解码成功，实际: $exifResult", exifResult is SignPhotoDecodeResult.Success)
            val exifSuccess = exifResult as SignPhotoDecodeResult.Success
            assertEquals(900, exifSuccess.width)
            assertEquals(1600, exifSuccess.height)

            val pngUri = insertMediaStoreImage(
                context = context,
                displayName = "cx_inst_alpha_${System.currentTimeMillis()}.png",
                mimeType = "image/png",
                width = 600,
                height = 400,
                color = Color.TRANSPARENT,
                isPng = true,
            )
            insertedUris += pngUri
            val pngResult = SignPhotoImageProcessor.decodeAndCompressDetailed(context, pngUri)
            assertTrue("透明 PNG 必须解码成功，实际: $pngResult", pngResult is SignPhotoDecodeResult.Success)
            val pngBytes = (pngResult as SignPhotoDecodeResult.Success).bytes
            val decodedPngJpeg = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)!!
            val px = decodedPngJpeg.getPixel(10, 10)
            assertTrue(Color.red(px) >= 240 && Color.green(px) >= 240 && Color.blue(px) >= 240)
            decodedPngJpeg.recycle()

            val uniqueA = SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(hiResSuccess.bytes)
            val uniqueB = SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(hiResSuccess.bytes)
            assertFalse(uniqueA.contentEquals(uniqueB))
            val decA = BitmapFactory.decodeByteArray(uniqueA, 0, uniqueA.size)
            val decB = BitmapFactory.decodeByteArray(uniqueB, 0, uniqueB.size)
            assertNotNull(decA)
            assertNotNull(decB)
            decA!!.recycle()
            decB!!.recycle()
        } finally {
            insertedUris.forEach { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
        }
    }

    @Test
    fun photoNormalSignViewModelDecodesMediaStorePhotoAndSubmitsSuccessfullyOnEmulator() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val mediaUri = insertMediaStoreImage(
            context = context,
            displayName = "cx_vm_sign_${System.currentTimeMillis()}.jpg",
            mimeType = "image/jpeg",
            width = 1600,
            height = 1200,
            color = Color.rgb(60, 150, 90),
            isPng = false,
        )
        val harness = createPhotoSignHarness(context, accountId = "cx_emu_1", uid = "99001", displayName = "模拟器同学")
        try {
            withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.uiState.first { it.detail != null }
            }
            assertTrue(harness.viewModel.uiState.value.detail!!.requiresPhoto)

            harness.viewModel.loadPhoto { SignPhotoImageProcessor.decodeAndCompressDetailed(context, mediaUri) }
            val loadedState = withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.uiState.first { !it.isProcessingPhoto && it.photo != null }
            }
            assertNull(loadedState.inputHintMessage)
            val preview = SignPhotoImageProcessor.decodePreviewBitmap(loadedState.photo!!.bytes)
            assertNotNull(preview)
            preview!!.recycle()

            harness.viewModel.executeSign(courseName = "计算机网络")
            val signedState = withTimeout(WAIT_TIMEOUT_MS) {
                harness.viewModel.uiState.first { !it.isExecuting && it.batchSummary != null }
            }
            assertTrue(signedState.batchSummary!!.reports.single().result is SignExecutionResult.Success)
            assertTrue(harness.uploadedRequests.any { it.startsWith("/api/token/uservalid") })
            assertTrue(harness.uploadedRequests.any { it.startsWith("/upload") })
            assertTrue(harness.uploadedRequests.any { it.startsWith("/pptSign/stuSignajax") })
        } finally {
            harness.close()
            runCatching { context.contentResolver.delete(mediaUri, null, null) }
        }
    }

    @Test
    fun realSystemPhotoPickerAndLiveCameraAndSubmitEndToEndOnEmulator() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context: Context = ApplicationProvider.getApplicationContext()
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)

        val mediaUri = insertMediaStoreImage(
            context = context,
            displayName = "cx_picker_real_${System.currentTimeMillis()}.jpg",
            mimeType = "image/jpeg",
            width = 2400,
            height = 1800,
            color = Color.rgb(35, 130, 195),
            isPng = false,
        )
        val harness = createPhotoSignHarness(context, accountId = "cx_emu_ui", uid = "99002", displayName = "模拟器实测同学")
        var scenario: ActivityScenario<ComponentActivity>? = null
        try {
            scenario = ActivityScenario.launch(ComponentActivity::class.java)
            scenario.onActivity { activity ->
                activity.setContent {
                    UniversityToolboxTheme(darkTheme = false, dynamicColor = false) {
                        ChaoxingSignExecutionScreen(
                            viewModel = harness.viewModel,
                            onBack = {},
                            courseName = "计算机网络",
                        )
                    }
                }
            }

            pickFirstPhotoViaSystemPicker(device, harness.viewModel)
            captureLiveCameraPhoto(device, harness.viewModel)
            submitAndAssertSignSuccess(device, harness.uploadedRequests)
        } finally {
            scenario?.close()
            harness.close()
            runCatching { context.contentResolver.delete(mediaUri, null, null) }
        }
    }

    private fun pickFirstPhotoViaSystemPicker(device: UiDevice, viewModel: ChaoxingSignExecutionViewModel) {
        val pickBtn = device.wait(Until.findObject(By.textContains("相册选图")), WAIT_TIMEOUT_MS)
        assertNotNull("应渲染出“相册选图”按钮", pickBtn)
        pickBtn.click()

        val pickerOpened = device.wait(
            Until.hasObject(By.pkg(Pattern.compile(".*media.*|.*documentsui.*|.*photopicker.*"))),
            WAIT_TIMEOUT_MS,
        )
        assertTrue("点击“相册选图”后应成功拉起系统相册选择器", pickerOpened)
        Thread.sleep(PICKER_SETTLE_MS)

        val photoTile = device.findObject(By.descContains("Photo taken"))
            ?: device.findObject(By.descContains("拍摄于"))
            ?: device.findObject(By.res(Pattern.compile(".*icon_thumbnail.*|.*media_item.*")))
        if (photoTile != null) {
            photoTile.click()
        } else {
            device.click(device.displayWidth * 5 / 6, device.displayHeight * 62 / 100)
        }

        val confirmPickerBtn = device.wait(
            Until.findObject(By.text(Pattern.compile("Add|Done|添加|完成|确定"))),
            PICKER_SETTLE_MS,
        )
        confirmPickerBtn?.click()

        val previewNode = device.wait(Until.findObject(By.desc("待上传照片")), WAIT_TIMEOUT_MS)
        assertNotNull(
            "从真实系统相册选图返回后必须渲染出待上传预览图；当前 hint=${viewModel.uiState.value.inputHintMessage}",
            previewNode,
        )
        assertNotNull("ViewModel 应持有有效照片字节", viewModel.uiState.value.photo)
        assertNull("选图成功后不应有任何错误提示", viewModel.uiState.value.inputHintMessage)
        assertNull("页面不得出现无法读取报错", device.findObject(By.textContains("无法读取")))
    }

    private fun captureLiveCameraPhoto(device: UiDevice, viewModel: ChaoxingSignExecutionViewModel) {
        val retakeBtn = device.wait(Until.findObject(By.textContains("重新拍照")), WAIT_TIMEOUT_MS)
        assertNotNull("已选图后按钮应切换为“重新拍照”", retakeBtn)
        retakeBtn.click()

        val shutterBtn = device.wait(
            Until.findObject(By.desc(Pattern.compile("Take photo|拍摄照片"))),
            WAIT_TIMEOUT_MS,
        )
        assertNotNull("点击重新拍照后应打开全屏相机并显示快门按钮", shutterBtn)
        Thread.sleep(CAMERA_WARMUP_MS)
        val beforeCameraBytes = viewModel.uiState.value.photo!!.bytes
        shutterBtn.click()

        val returnedSubmit = device.wait(Until.findObject(By.textContains("提交签到")), WAIT_TIMEOUT_MS)
        assertNotNull("拍摄完成后应返回签到页", returnedSubmit)
        Thread.sleep(CAMERA_SETTLE_MS)
        val afterCameraBytes = viewModel.uiState.value.photo!!.bytes
        assertFalse("现场拍照应替换为最新拍摄的照片字节", beforeCameraBytes.contentEquals(afterCameraBytes))
        assertNull("现场拍照完成后不应有报错提示", viewModel.uiState.value.inputHintMessage)
    }

    private fun submitAndAssertSignSuccess(device: UiDevice, uploadedRequests: List<String>) {
        val submitBtn = device.wait(Until.findObject(By.text("提交签到")), WAIT_TIMEOUT_MS)
        assertNotNull(submitBtn)
        submitBtn.click()
        val successBadge = device.wait(Until.findObject(By.textContains("签到成功")), WAIT_TIMEOUT_MS)
        assertNotNull("提交签到后页面应展示签到成功回执", successBadge)
        assertTrue(uploadedRequests.any { it.startsWith("/api/token/uservalid") })
        assertTrue(uploadedRequests.any { it.startsWith("/upload") })
        assertTrue(uploadedRequests.any { it.startsWith("/pptSign/stuSignajax") })
    }

    private class PhotoSignHarness(
        val viewModel: ChaoxingSignExecutionViewModel,
        val uploadedRequests: CopyOnWriteArrayList<String>,
        private val okHttp: OkHttpClient,
        private val database: ChaoxingDatabase,
        private val server: MockWebServer,
    ) {
        fun close() {
            okHttp.dispatcher.cancelAll()
            okHttp.dispatcher.executorService.shutdown()
            database.close()
            server.close()
        }
    }

    private fun createPhotoSignHarness(
        context: Context,
        accountId: String,
        uid: String,
        displayName: String,
    ): PhotoSignHarness {
        val uploadedRequests = CopyOnWriteArrayList<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                uploadedRequests += request.target
                return when {
                    request.target.startsWith("/v2/apis/active/getPPTActiveInfo") ->
                        MockResponse.Builder().code(HTTP_OK).body(PHOTO_NORMAL_SIGN_DETAIL_JSON).build()

                    request.target.startsWith("/newsign/preSign") ->
                        MockResponse.Builder().code(HTTP_OK).body("<div class='zactives'><a>签到</a></div>").build()

                    request.target.startsWith("/api/token/uservalid") ->
                        MockResponse.Builder().code(HTTP_OK).body("""{"result":true,"_token":"emu_tok_001"}""").build()

                    request.target.startsWith("/upload") ->
                        MockResponse.Builder()
                            .code(HTTP_OK)
                            .body("""{"result":true,"objectId":"emu_obj_777"}""")
                            .build()

                    request.target.startsWith("/pptSign/stuSignajax") ->
                        MockResponse.Builder().code(HTTP_OK).body("success").build()

                    else -> MockResponse.Builder().code(HTTP_OK).body("""{"result":1}""").build()
                }
            }
        }
        server.start()

        val database = Room.inMemoryDatabaseBuilder(context, ChaoxingDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            database.accountDao().upsert(
                ChaoxingAccountEntity(
                    accountId = accountId,
                    uid = uid,
                    fid = "122",
                    maskedAccount = "138****0001",
                    displayName = displayName,
                    schoolName = "示例大学",
                    avatarUrl = "",
                    encryptedPasswordCiphertext = null,
                    encryptedCookieVaultRef = accountId,
                    isPrimary = true,
                    isEnabled = true,
                    sessionStatus = ChaoxingAccountManager.SESSION_ACTIVE,
                    lastVerifiedAtMs = FIXED_NOW_MS,
                    createdAtMs = FIXED_NOW_MS,
                ),
            )
        }

        val cookieVault = AccountCookieVault(InMemoryAccountCookieStorage())
        val okHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .addInterceptor(AccountSessionInterceptor(cookieVault))
            .build()
        val baseUrl = server.url("/").toString().trimEnd('/')
        val endpoints = ChaoxingEndpointConfig(
            passportBaseUrl = baseUrl,
            ssoBaseUrl = baseUrl,
            mooc1ApiBaseUrl = baseUrl,
            mooc2AnsBaseUrl = baseUrl,
            mobilelearnBaseUrl = baseUrl,
            panYzBaseUrl = baseUrl,
            captchaBaseUrl = baseUrl,
            photoBaseUrl = baseUrl,
        )
        val remote = ChaoxingRemoteDataSource(
            executor = ChaoxingHttpExecutor(okHttp),
            cookieVault = cookieVault,
            htmlParser = ChaoxingHtmlParser(),
            endpointConfig = endpoints,
            dispatchers = DefaultDispatcherProvider,
        )
        val fixedClock = TimeProvider { FIXED_NOW_MS }
        val licenseCoordinator = LicenseCoordinator(UnlockedLicenseEngine(), fixedClock)
        val limiter = ChaoxingRateLimitCoordinator(
            globalLimiter = TokenBucketRateLimiter(CAPACITY, CAPACITY, PERIOD_MS, fixedClock),
            jitterStrategy = JitterStrategy { _, _ -> 0L },
            delayFn = {},
        )
        val coordinator = MultiAccountSignCoordinator(
            accountDao = database.accountDao(),
            signRecordDao = database.signRecordDao(),
            strategyDispatcher = SignStrategyDispatcher(
                remoteDataSource = remote,
                handlers = setOf(PhotoSignActionHandler(remote)),
                timeProvider = fixedClock,
            ),
            rateLimitCoordinator = limiter,
            licenseCoordinator = licenseCoordinator,
            timeProvider = fixedClock,
        )
        val viewModel = ChaoxingSignExecutionViewModel(
            route = ChaoxingNavKey.SignExecution(accountId, 2001L, 1001L, 7099L, "计算机网络"),
            accountDao = database.accountDao(),
            presetLocationDao = database.presetLocationDao(),
            remoteDataSource = remote,
            signCoordinator = coordinator,
            licenseCoordinator = licenseCoordinator,
            barcodeScanner = StubScanner,
            locationService = StubLocationService,
            timeProvider = fixedClock,
        )
        return PhotoSignHarness(viewModel, uploadedRequests, okHttp, database, server)
    }

    private fun insertMediaStoreImage(
        context: Context,
        displayName: String,
        mimeType: String,
        width: Int,
        height: Int,
        color: Int,
        isPng: Boolean,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ChaoxingTest")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        context.contentResolver.openOutputStream(uri)!!.use { out ->
            val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            assertTrue(bmp.compress(format, 90, out))
        }
        bmp.recycle()
        val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        context.contentResolver.update(uri, done, null, null)
        return uri
    }

    private fun insertMediaStoreExifRotatedJpeg(context: Context, displayName: String): Uri {
        val temp = File(context.cacheDir, displayName)
        try {
            val bmp = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(90, 140, 200))
            FileOutputStream(temp).use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 90, out))
            }
            bmp.recycle()
            ExifInterface(temp.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ChaoxingTest")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            context.contentResolver.openOutputStream(uri)!!.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            return uri
        } finally {
            temp.delete()
        }
    }

    private object StubScanner : BarcodeScanner {
        override suspend fun scanImageUri(uri: Uri): AppResult<List<BarcodeScanResult>> = AppResult.Success(emptyList())

        override suspend fun scanBitmap(bitmap: Bitmap): AppResult<List<BarcodeScanResult>> =
            AppResult.Success(emptyList())
    }

    private object StubLocationService : ChaoxingLocationService {
        override suspend fun getCurrentLocation(): AppResult<ResolvedPlace> = error("Unused")

        override suspend fun searchPlaces(query: String, proximityGcj: GeoPoint?): AppResult<List<ResolvedPlace>> =
            AppResult.Success(emptyList())

        override suspend fun reverseGeocodeGcj02(gcjLatitude: Double, gcjLongitude: Double): String? = null
    }

    private class UnlockedLicenseEngine : LicenseEngine {
        override val state: StateFlow<LicenseState> = MutableStateFlow(
            LicenseState.Unlocked(LicenseEntitlement("EMU-1", LicenseTier.FULL, setOf("*"), 3, null, false)),
        )

        override suspend fun getDeviceChallenge(): String = "EMU-1"

        override suspend fun activate(rawKeyInput: String): Result<LicenseEntitlement> =
            Result.failure(UnsupportedOperationException())

        override suspend fun syncTrustedNetworkTime(serverEpochSec: Long) = Unit

        override suspend fun updateRevokedList(revokedIds: Set<String>) = Unit

        override suspend fun clearLicense() = Unit
    }

    companion object {
        private const val HTTP_OK = 200
        private const val FIXED_NOW_MS = 1_700_000_000_000L
        private const val CAPACITY = 20
        private const val PERIOD_MS = 1000L
        private const val WAIT_TIMEOUT_MS = 10_000L
        private const val PICKER_SETTLE_MS = 1_500L
        private const val CAMERA_WARMUP_MS = 2_000L
        private const val CAMERA_SETTLE_MS = 1_000L
        private val PHOTO_NORMAL_SIGN_DETAIL_JSON = """
            {
              "result": 1,
              "data": {
                "id": 7099,
                "clazzid": 1001,
                "name": "计算机网络普通拍照签到",
                "activeType": 2,
                "otherId": 0,
                "status": 1,
                "ifphoto": 1,
                "ifopenAddress": 0,
                "ifNeedVCode": 0,
                "starttime": 1700000000000
              }
            }
        """.trimIndent()
    }
}
