package io.github.onprs.universitytoolbox.feature.chaoxing.impl.ui.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.roundToInt

/**
 * 拍照签到图片解码与标准化压缩结果。
 */
internal sealed interface SignPhotoDecodeResult {
    class Success(val bytes: ByteArray, val width: Int, val height: Int) : SignPhotoDecodeResult

    data class Failure(val message: String) : SignPhotoDecodeResult
}

/**
 * 拍照签到图片流式降采样、EXIF 方向矫正与标准化 JPEG 压缩处理器：
 * - API 28+ 优先走原生 `ImageDecoder`（一步完成 HEIC/AVIF/WebP/PNG/JPEG 解码、EXIF 旋正与目标尺寸缩放）；
 * - 兼容非 seekable `ContentProvider` 一次性流及 API 26-27：单次流式落盘至临时缓存文件后降级 `BitmapFactory` + `ExifInterface`；
 * - 严禁对 `inJustDecodeBounds = true` 的返回值判空；自动为带透明通道的图片铺白底并控制上传体积。
 */
internal object SignPhotoImageProcessor {
    const val MAX_UPLOAD_DIMENSION_PX = 1920
    const val MAX_PREVIEW_DIMENSION_PX = 360

    private const val JPEG_COMPRESS_QUALITY = 85
    private const val JPEG_FALLBACK_QUALITY = 72
    private const val MAX_UPLOAD_JPEG_BYTES = 4 * 1024 * 1024
    private const val MAX_SOURCE_FILE_BYTES = 50L * 1024L * 1024L
    private const val STREAM_BUFFER_SIZE = 16 * 1024
    private const val SAMPLE_SCALE_STEP = 2
    private const val ROTATE_90 = 90f
    private const val ROTATE_180 = 180f
    private const val ROTATE_270 = 270f

    fun computeInSampleSize(srcWidth: Int, srcHeight: Int, maxDimensionPx: Int): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxDimensionPx <= 0) {
            return 1
        }
        val largestSide = maxOf(srcWidth, srcHeight)
        var sampleSize = 1
        while (largestSide / (sampleSize * SAMPLE_SCALE_STEP) >= maxDimensionPx) {
            sampleSize *= SAMPLE_SCALE_STEP
        }
        return sampleSize
    }

    fun decodeAndCompressFromUri(
        context: Context,
        uri: Uri,
        maxDimensionPx: Int = MAX_UPLOAD_DIMENSION_PX,
    ): ByteArray? = when (val res = decodeAndCompressDetailed(context, uri, maxDimensionPx)) {
        is SignPhotoDecodeResult.Success -> res.bytes
        is SignPhotoDecodeResult.Failure -> null
    }

    fun decodeAndCompressDetailed(
        context: Context,
        uri: Uri,
        maxDimensionPx: Int = MAX_UPLOAD_DIMENSION_PX,
    ): SignPhotoDecodeResult {
        val directDecoded = decodeWithImageDecoderFromUri(context, uri, maxDimensionPx)
        if (directDecoded != null) {
            return encodeBitmapToResult(directDecoded, maxDimensionPx)
        }
        return decodeViaTempFileFallback(context, uri, maxDimensionPx)
    }

    fun decodePreviewBitmap(bytes: ByteArray, maxDimensionPx: Int = MAX_PREVIEW_DIMENSION_PX): Bitmap? = runCatching {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOptions)
    }.getOrNull()

    private fun decodeWithImageDecoderFromUri(context: Context, uri: Uri, maxDimensionPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            decodeImageSource(source, maxDimensionPx)
        }.getOrNull()
    }

    private fun decodeWithImageDecoderFromFile(file: File, maxDimensionPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return runCatching {
            val source = ImageDecoder.createSource(file)
            decodeImageSource(source, maxDimensionPx)
        }.getOrNull()
    }

    private fun decodeImageSource(source: ImageDecoder.Source, maxDimensionPx: Int): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return null
        }
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            if (width > 0 && height > 0 && maxDimensionPx > 0) {
                val longest = maxOf(width, height)
                if (longest > maxDimensionPx) {
                    val ratio = maxDimensionPx.toFloat() / longest.toFloat()
                    val targetW = (width * ratio).roundToInt().coerceAtLeast(1)
                    val targetH = (height * ratio).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        }
    }

    private fun decodeViaTempFileFallback(context: Context, uri: Uri, maxDimensionPx: Int): SignPhotoDecodeResult {
        val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return SignPhotoDecodeResult.Failure("无法打开所选照片，请检查相册权限或重新选择")

        val tempFile = runCatching {
            File.createTempFile("cx_sign_photo_", ".tmp", context.cacheDir)
        }.getOrNull()
            ?: run {
                runCatching { stream.close() }
                return SignPhotoDecodeResult.Failure("无法创建临时图片缓存，请清理存储空间后重试")
            }

        try {
            val copyError = stream.use { input -> copyBoundedToFile(input, tempFile) }
            if (copyError != null) {
                return SignPhotoDecodeResult.Failure(copyError)
            }

            val bitmap = decodeWithImageDecoderFromFile(tempFile, maxDimensionPx)
                ?: decodeTempFileWithBitmapFactory(tempFile, maxDimensionPx)
                ?: return SignPhotoDecodeResult.Failure("无法解析所选图片，请更换常见照片格式（JPG/PNG/HEIC）后重试")

            return encodeBitmapToResult(bitmap, maxDimensionPx)
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun copyBoundedToFile(input: InputStream, target: File): String? {
        var totalBytes = 0L
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        val ok = runCatching {
            FileOutputStream(target).use { out ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    totalBytes += read
                    if (totalBytes > MAX_SOURCE_FILE_BYTES) {
                        return "所选图片体积过大，请选择其他照片"
                    }
                    out.write(buffer, 0, read)
                }
            }
        }.isSuccess
        return when {
            !ok -> "读取所选图片数据时出错，请重新选择"
            totalBytes <= 0L -> "所选照片文件为空，请重新选择"
            else -> null
        }
    }

    internal fun decodeTempFileWithBitmapFactory(file: File, maxDimensionPx: Int): Bitmap? = runCatching {
        val path = file.absolutePath
        val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // 注意：inJustDecodeBounds=true 按 Android 规范永远返回 null，仅填充 outWidth / outHeight，严禁判空返回。
        BitmapFactory.decodeFile(path, boundsOptions)
        val rawWidth = boundsOptions.outWidth
        val rawHeight = boundsOptions.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) {
            return null
        }

        val orientation = readExifOrientation(path)
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(rawWidth, rawHeight, maxDimensionPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val sampled = BitmapFactory.decodeFile(path, decodeOptions) ?: return null
        val oriented = applyExifOrientation(sampled, orientation)
        if (oriented !== sampled) {
            sampled.recycle()
        }
        oriented
    }.getOrNull()

    private fun readExifOrientation(filePath: String): Int = runCatching {
        ExifInterface(filePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = buildExifMatrix(orientation) ?: return source
        return runCatching {
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrDefault(source)
    }

    private fun buildExifMatrix(orientation: Int): Matrix? {
        val (rotateDegrees, scaleX, scaleY) = EXIF_TRANSFORMS[orientation] ?: return null
        return Matrix().apply {
            if (rotateDegrees != 0f) {
                postRotate(rotateDegrees)
            }
            if (scaleX != 1f || scaleY != 1f) {
                postScale(scaleX, scaleY)
            }
        }
    }

    private val EXIF_TRANSFORMS: Map<Int, Triple<Float, Float, Float>> = mapOf(
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL to Triple(0f, -1f, 1f),
        ExifInterface.ORIENTATION_ROTATE_180 to Triple(ROTATE_180, 1f, 1f),
        ExifInterface.ORIENTATION_FLIP_VERTICAL to Triple(0f, 1f, -1f),
        ExifInterface.ORIENTATION_TRANSPOSE to Triple(ROTATE_90, -1f, 1f),
        ExifInterface.ORIENTATION_ROTATE_90 to Triple(ROTATE_90, 1f, 1f),
        ExifInterface.ORIENTATION_TRANSVERSE to Triple(ROTATE_270, -1f, 1f),
        ExifInterface.ORIENTATION_ROTATE_270 to Triple(ROTATE_270, 1f, 1f),
    )

    private fun encodeBitmapToResult(source: Bitmap, maxDimensionPx: Int): SignPhotoDecodeResult {
        var softwareBitmap: Bitmap? = null
        var scaled: Bitmap? = null
        var flattened: Bitmap? = null
        return try {
            softwareBitmap = ensureSoftwareBitmap(source)
            scaled = scaleDownIfNeeded(softwareBitmap, maxDimensionPx)
            flattened = flattenAlphaIfNeeded(scaled)
            val width = flattened.width
            val height = flattened.height
            val bytes = compressToJpegBytes(flattened)
            if (bytes != null) {
                SignPhotoDecodeResult.Success(bytes = bytes, width = width, height = height)
            } else {
                SignPhotoDecodeResult.Failure("图片压缩失败，请更换其他照片重试")
            }
        } catch (_: Throwable) {
            SignPhotoDecodeResult.Failure("图片处理异常，请更换其他照片重试")
        } finally {
            recycleDistinct(source, softwareBitmap, scaled, flattened)
        }
    }

    private fun ensureSoftwareBitmap(source: Bitmap): Bitmap =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: source
        } else {
            source
        }

    private fun scaleDownIfNeeded(source: Bitmap, maxDimensionPx: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxDimensionPx || maxDimensionPx <= 0) {
            return source
        }
        val ratio = maxDimensionPx.toFloat() / longest.toFloat()
        val targetWidth = (source.width * ratio).roundToInt().coerceAtLeast(1)
        val targetHeight = (source.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
    }

    private fun flattenAlphaIfNeeded(source: Bitmap): Bitmap {
        if (!source.hasAlpha()) {
            return source
        }
        val opaque = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(opaque)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(source, 0f, 0f, null)
        return opaque
    }

    private fun compressToJpegBytes(bitmap: Bitmap): ByteArray? {
        val primaryOut = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_COMPRESS_QUALITY, primaryOut)) {
            return null
        }
        val primaryBytes = primaryOut.toByteArray()
        if (primaryBytes.isEmpty()) {
            return null
        }
        if (primaryBytes.size <= MAX_UPLOAD_JPEG_BYTES) {
            return primaryBytes
        }
        val fallbackOut = ByteArrayOutputStream()
        val fallbackOk = bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_FALLBACK_QUALITY, fallbackOut)
        val fallbackBytes = fallbackOut.toByteArray()
        return if (fallbackOk && fallbackBytes.isNotEmpty()) fallbackBytes else primaryBytes
    }

    private fun recycleDistinct(vararg bitmaps: Bitmap?) {
        val seen = LinkedHashSet<Bitmap>()
        for (bitmap in bitmaps) {
            if (bitmap != null && seen.add(bitmap) && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
