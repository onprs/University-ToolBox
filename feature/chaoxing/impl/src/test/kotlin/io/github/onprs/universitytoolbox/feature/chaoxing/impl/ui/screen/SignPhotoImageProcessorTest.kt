package io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign.SignPhotoPayloadHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignPhotoImageProcessorTest {
    @Test
    fun `native graphics decodeStream with inJustDecodeBounds returns null and processor decodes oversized jpeg`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val photoFile = File(context.cacheDir, "native_real_photo.jpg")
        try {
            writeSolidBitmap(photoFile, width = 2600, height = 1950, color = Color.rgb(30, 140, 210), isPng = false)

            val uri = Uri.fromFile(photoFile)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsReturn = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            // 真机 Android 规范：inJustDecodeBounds=true 时 decodeStream 必然返回 null，仅填充宽高
            assertNull(boundsReturn)
            assertEquals(2600, bounds.outWidth)
            assertEquals(1950, bounds.outHeight)

            val result = SignPhotoImageProcessor.decodeAndCompressDetailed(context, uri)
            assertTrue("真实 Skia 引擎下合法相册图片必须解码成功，实际: $result", result is SignPhotoDecodeResult.Success)
            val success = result as SignPhotoDecodeResult.Success
            assertTrue(success.bytes.size > 4)
            assertEquals(0xFF.toByte(), success.bytes[0])
            assertEquals(0xD8.toByte(), success.bytes[1])
            assertEquals(0xFF.toByte(), success.bytes[success.bytes.size - 2])
            assertEquals(0xD9.toByte(), success.bytes[success.bytes.size - 1])
            assertEquals(SignPhotoImageProcessor.MAX_UPLOAD_DIMENSION_PX, maxOf(success.width, success.height))

            val preview = SignPhotoImageProcessor.decodePreviewBitmap(success.bytes)
            assertNotNull(preview)
            assertTrue(maxOf(preview!!.width, preview.height) <= SignPhotoImageProcessor.MAX_PREVIEW_DIMENSION_PX * 2)
            preview.recycle()

            assertEquals(4, SignPhotoImageProcessor.computeInSampleSize(12000, 9000, 1920))
            assertEquals(1, SignPhotoImageProcessor.computeInSampleSize(1280, 960, 1920))
            assertNull(SignPhotoImageProcessor.decodePreviewBitmap(byteArrayOf()))
        } finally {
            photoFile.delete()
        }
    }

    @Test
    fun `rotates exif portrait jpeg upright across both bitmap factory fallback and full uri pipeline`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val photoFile = File(context.cacheDir, "exif_rotated_photo.jpg")
        try {
            writeSolidBitmap(photoFile, width = 1600, height = 900, color = Color.rgb(80, 160, 90), isPng = false)
            ExifInterface(photoFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            // 1. 直接验证 BitmapFactory + ExifInterface 降级路径（覆盖 API 26-27 与非 ImageDecoder 场景）
            val fallbackBitmap = SignPhotoImageProcessor.decodeTempFileWithBitmapFactory(
                photoFile,
                SignPhotoImageProcessor.MAX_UPLOAD_DIMENSION_PX,
            )
            assertNotNull(fallbackBitmap)
            assertEquals(900, fallbackBitmap!!.width)
            assertEquals(1600, fallbackBitmap.height)
            fallbackBitmap.recycle()

            // 2. 验证完整 URI 解码压缩链路产出正向竖图 JPEG
            val res = SignPhotoImageProcessor.decodeAndCompressDetailed(context, Uri.fromFile(photoFile))
            assertTrue(res is SignPhotoDecodeResult.Success)
            val success = res as SignPhotoDecodeResult.Success
            assertEquals(900, success.width)
            assertEquals(1600, success.height)
        } finally {
            photoFile.delete()
        }
    }

    @Test
    fun `flattens transparent png onto white background instead of black when encoding jpeg`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val pngFile = File(context.cacheDir, "transparent_screenshot.png")
        try {
            val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.TRANSPARENT)
            for (x in 150 until 250) {
                for (y in 100 until 200) {
                    bitmap.setPixel(x, y, Color.rgb(20, 80, 200))
                }
            }
            FileOutputStream(pngFile).use { out ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
            bitmap.recycle()

            val res = SignPhotoImageProcessor.decodeAndCompressDetailed(context, Uri.fromFile(pngFile))
            assertTrue(res is SignPhotoDecodeResult.Success)
            val bytes = (res as SignPhotoDecodeResult.Success).bytes
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
            val cornerPixel = decoded.getPixel(10, 10)
            val rgbInfo = "(${Color.red(cornerPixel)},${Color.green(cornerPixel)},${Color.blue(cornerPixel)})"
            // 透明角落铺白底后应接近纯白（R/G/B >= 240），而不是纯黑（0, 0, 0）
            assertTrue(
                "透明像素应铺白底，实际 RGB=$rgbInfo",
                Color.red(cornerPixel) >= 240 && Color.green(cornerPixel) >= 240 && Color.blue(cornerPixel) >= 240,
            )
            decoded.recycle()
        } finally {
            pngFile.delete()
        }
    }

    @Test
    fun `succeeds on one-shot non-reopenable content uri stream and cleans up temp cache file`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val rawJpeg = ByteArrayOutputStream().use { out ->
            val src = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
            src.eraseColor(Color.rgb(200, 100, 50))
            assertTrue(src.compress(Bitmap.CompressFormat.JPEG, 88, out))
            src.recycle()
            out.toByteArray()
        }
        val wasClosed = AtomicBoolean(false)
        val oneShotStream = object : FilterInputStream(ByteArrayInputStream(rawJpeg)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (wasClosed.get()) {
                    throw IOException("One-shot stream cannot be read again after close")
                }
                return super.read(b, off, len)
            }

            override fun close() {
                wasClosed.set(true)
                super.close()
            }
        }
        val fakeContentUri = Uri.parse("content://com.example.oneshot.provider/item/42")
        Shadows.shadowOf(context.contentResolver).registerInputStream(fakeContentUri, oneShotStream)

        val beforeTempFiles = context.cacheDir.listFiles { f -> f.name.startsWith("cx_sign_photo_") }?.size ?: 0
        val res = SignPhotoImageProcessor.decodeAndCompressDetailed(context, fakeContentUri)

        assertTrue("一次性只读 ContentProvider 流应通过单次落盘兜底成功解码，实际: $res", res is SignPhotoDecodeResult.Success)
        val success = res as SignPhotoDecodeResult.Success
        assertEquals(1200, success.width)
        assertEquals(900, success.height)
        assertTrue(wasClosed.get())
        val afterTempFiles = context.cacheDir.listFiles { f -> f.name.startsWith("cx_sign_photo_") }?.size ?: 0
        assertEquals("临时缓存文件必须在解码结束后自动清理", beforeTempFiles, afterTempFiles)
    }

    @Test
    fun `returns descriptive failures for missing empty and corrupted photo files`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val emptyFile = File(context.cacheDir, "empty_photo.jpg").apply { writeBytes(byteArrayOf()) }
        val corruptedFile = File(context.cacheDir, "corrupted_photo.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        try {
            val missing = SignPhotoImageProcessor.decodeAndCompressDetailed(
                context,
                Uri.parse("file:///definitely_missing_sign_photo.jpg"),
            )
            assertTrue(missing is SignPhotoDecodeResult.Failure)
            assertTrue((missing as SignPhotoDecodeResult.Failure).message.contains("无法打开"))

            val empty = SignPhotoImageProcessor.decodeAndCompressDetailed(context, Uri.fromFile(emptyFile))
            assertTrue(empty is SignPhotoDecodeResult.Failure)
            assertTrue((empty as SignPhotoDecodeResult.Failure).message.contains("为空"))

            val corrupted = SignPhotoImageProcessor.decodeAndCompressDetailed(context, Uri.fromFile(corruptedFile))
            assertTrue(corrupted is SignPhotoDecodeResult.Failure)
            assertTrue((corrupted as SignPhotoDecodeResult.Failure).message.contains("无法解析"))
            assertNull(SignPhotoImageProcessor.decodeAndCompressFromUri(context, Uri.fromFile(corruptedFile)))
        } finally {
            emptyFile.delete()
            corruptedFile.delete()
        }
    }

    @Test
    fun `payload helper injects unique lossless jpeg comment so repeated uploads get distinct hashes`() {
        val baseJpeg = ByteArrayOutputStream().use { out ->
            val src = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
            src.eraseColor(Color.rgb(66, 133, 244))
            assertTrue(src.compress(Bitmap.CompressFormat.JPEG, 85, out))
            src.recycle()
            out.toByteArray()
        }

        val uploadA = SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(baseJpeg)
        val uploadB = SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(baseJpeg)

        assertFalse("两次生成的上传字节不应完全相同", uploadA.contentEquals(uploadB))
        assertNotEquals(sha256Hex(uploadA), sha256Hex(uploadB))

        val decodedA = BitmapFactory.decodeByteArray(uploadA, 0, uploadA.size)
        val decodedB = BitmapFactory.decodeByteArray(uploadB, 0, uploadB.size)
        assertNotNull("注入随机注释段后的 JPEG 必须可被 Skia 正常解码", decodedA)
        assertNotNull("第二次注入随机注释段后的 JPEG 必须可被 Skia 正常解码", decodedB)
        assertEquals(640, decodedA!!.width)
        assertEquals(480, decodedA.height)
        assertEquals(640, decodedB!!.width)
        assertEquals(480, decodedB.height)
        decodedA.recycle()
        decodedB.recycle()

        val rawStub = byteArrayOf(1, 2, 3)
        assertTrue(rawStub.contentEquals(SignPhotoPayloadHelper.ensureUniqueJpegUploadBytes(rawStub)))

        val nameA = SignPhotoPayloadHelper.buildUniquePhotoFileName("proof.jpg", nowMs = 1_700_000_000_000L)
        val nameB = SignPhotoPayloadHelper.buildUniquePhotoFileName("proof.jpg", nowMs = 1_700_000_000_000L)
        assertTrue(nameA.endsWith(".jpg") && nameA.startsWith("proof_1700000000000_"))
        assertNotEquals(nameA, nameB)
    }

    private fun writeSolidBitmap(file: File, width: Int, height: Int, color: Int, isPng: Boolean) {
        val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.eraseColor(color)
        FileOutputStream(file).use { out ->
            val fmt = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            assertTrue(source.compress(fmt, 90, out))
        }
        source.recycle()
    }

    private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
