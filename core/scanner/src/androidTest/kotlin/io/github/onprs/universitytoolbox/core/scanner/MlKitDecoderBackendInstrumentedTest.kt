package io.github.onprs.universitytoolbox.core.scanner

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MlKitDecoderBackendInstrumentedTest {
    @Test
    fun downsamplesOversizedMediaStorePhotoOnAndroidRuntime() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val temp = File(context.cacheDir, "scanner_inst_${System.currentTimeMillis()}.jpg")
        var insertedUri: Uri? = null
        try {
            val bmp = Bitmap.createBitmap(3200, 2400, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(20, 90, 170))
            FileOutputStream(temp).use { out ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 85, out))
            }
            bmp.recycle()
            ExifInterface(temp.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, temp.name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ScannerTest")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
            insertedUri = uri
            context.contentResolver.openOutputStream(uri)!!.use { out ->
                temp.inputStream().use { input -> input.copyTo(out) }
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)

            val backend = MlKitDecoderBackend(
                context = context,
                ioDispatcher = Dispatchers.IO,
                timeProvider = TimeProvider.System,
            )
            val sampled = backend.decodeDownsampledBitmapIfOversized(uri)
            assertNotNull("真实 Android 运行时下超大图片必须触发降采样返回非空位图", sampled)
            assertTrue(
                maxOf(sampled!!.bitmap.width, sampled.bitmap.height) <=
                    MlKitDecoderBackend.MAX_STATIC_DECODE_DIMENSION_PX,
            )
            assertEquals(90, sampled.rotationDegrees)
            sampled.bitmap.recycle()
        } finally {
            temp.delete()
            insertedUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
        }
    }
}
