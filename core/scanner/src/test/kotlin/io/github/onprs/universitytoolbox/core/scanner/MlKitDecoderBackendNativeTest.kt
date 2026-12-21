package io.github.onprs.universitytoolbox.core.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MlKitDecoderBackendNativeTest {
    @Test
    fun `downsamples oversized gallery qr image under real skia inJustDecodeBounds semantics`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val backend = MlKitDecoderBackend(
            context = context,
            ioDispatcher = Dispatchers.Unconfined,
            timeProvider = TimeProvider { 1_700_000_000_000L },
        )
        val largeFile = File(context.cacheDir, "oversized_qr_photo.jpg")
        val smallFile = File(context.cacheDir, "small_qr_photo.jpg")
        try {
            writeSolidJpeg(largeFile, width = 3200, height = 2400)
            ExifInterface(largeFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            writeSolidJpeg(smallFile, width = 1200, height = 900)

            // 确认处于真实 Skia 行为：inJustDecodeBounds=true 必须返回 null
            val probeOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val probeBitmap = context.contentResolver.openInputStream(Uri.fromFile(largeFile))?.use { stream ->
                BitmapFactory.decodeStream(stream, null, probeOpts)
            }
            assertNull(probeBitmap)
            assertEquals(3200, probeOpts.outWidth)

            val sampled = backend.decodeDownsampledBitmapIfOversized(Uri.fromFile(largeFile))
            assertNotNull("超大二维码图片必须触发降采样返回有效位图，而非因 inJustDecodeBounds 返回 null", sampled)
            assertTrue(
                maxOf(sampled!!.bitmap.width, sampled.bitmap.height) <=
                    MlKitDecoderBackend.MAX_STATIC_DECODE_DIMENSION_PX,
            )
            assertEquals(90, sampled.rotationDegrees)
            sampled.bitmap.recycle()

            assertNull(backend.decodeDownsampledBitmapIfOversized(Uri.fromFile(smallFile)))
        } finally {
            largeFile.delete()
            smallFile.delete()
        }
    }

    private fun writeSolidJpeg(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(25, 110, 190))
        FileOutputStream(file).use { out ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out))
        }
        bitmap.recycle()
    }
}
