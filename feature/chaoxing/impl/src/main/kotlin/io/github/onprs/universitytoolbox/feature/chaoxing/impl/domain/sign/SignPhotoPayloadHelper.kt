package io.github.onprs.universitytoolbox.feature.chaoxing.impl.domain.sign

import java.security.SecureRandom

/**
 * 拍照签到上传载荷工具：
 * 超星云盘会对相同文件哈希去重并返回同一个 `objectId`，在多账号帮签或重复使用同一张相册照片时可能触发
 * “签到环境异常，请重新进入签到页”风控。本工具在标准 JPEG 的 EOI 标记前注入无损随机 COM 注释段，
 * 在不改变画面像素的前提下确保每次上传均产生独立哈希与新 `objectId`。
 */
internal object SignPhotoPayloadHelper {
    private val secureRandom = SecureRandom()

    private const val JPEG_MARKER_PREFIX = 0xFF.toByte()
    private const val JPEG_SOI_MARKER = 0xD8.toByte()
    private const val JPEG_EOI_MARKER = 0xD9.toByte()
    private const val JPEG_COM_MARKER = 0xFE.toByte()
    private const val MIN_JPEG_LENGTH = 4
    private const val NONCE_BYTES = 8
    private const val FILENAME_NONCE_BYTES = 4
    private const val COM_LENGTH_FIELD_BYTES = 2
    private const val HEX_MASK = 0xFF
    private const val HEX_RADIX = 16
    private const val HEX_PAD_WIDTH = 2
    private const val BYTE_SHIFT = 8

    fun ensureUniqueJpegUploadBytes(rawBytes: ByteArray): ByteArray {
        val eoiIndex = findJpegEoiIndex(rawBytes)
        if (eoiIndex < 0) {
            return rawBytes
        }
        val nonceAscii = generateHexNonce(NONCE_BYTES).toByteArray(Charsets.US_ASCII)
        val segmentLength = nonceAscii.size + COM_LENGTH_FIELD_BYTES
        val commentSegment = ByteArray(COM_LENGTH_FIELD_BYTES + segmentLength)
        commentSegment[0] = JPEG_MARKER_PREFIX
        commentSegment[1] = JPEG_COM_MARKER
        commentSegment[2] = ((segmentLength ushr BYTE_SHIFT) and HEX_MASK).toByte()
        commentSegment[3] = (segmentLength and HEX_MASK).toByte()
        System.arraycopy(nonceAscii, 0, commentSegment, 4, nonceAscii.size)

        val output = ByteArray(rawBytes.size + commentSegment.size)
        System.arraycopy(rawBytes, 0, output, 0, eoiIndex)
        System.arraycopy(commentSegment, 0, output, eoiIndex, commentSegment.size)
        System.arraycopy(rawBytes, eoiIndex, output, eoiIndex + commentSegment.size, rawBytes.size - eoiIndex)
        return output
    }

    fun buildUniquePhotoFileName(originalName: String?, nowMs: Long = System.currentTimeMillis()): String {
        val rawStem = originalName.orEmpty()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .substringBeforeLast('.')
            .trim()
            .filter { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '-' }
            .ifBlank { "sign_photo" }
            .take(MAX_STEM_LENGTH)
        val suffix = generateHexNonce(FILENAME_NONCE_BYTES)
        return "${rawStem}_${nowMs}_$suffix.jpg"
    }

    private fun findJpegEoiIndex(bytes: ByteArray): Int {
        if (bytes.size < MIN_JPEG_LENGTH ||
            bytes[0] != JPEG_MARKER_PREFIX ||
            bytes[1] != JPEG_SOI_MARKER
        ) {
            return -1
        }
        for (index in bytes.size - 2 downTo 2) {
            if (bytes[index] == JPEG_MARKER_PREFIX && bytes[index + 1] == JPEG_EOI_MARKER) {
                return index
            }
        }
        return -1
    }

    private fun generateHexNonce(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString(separator = "") { b ->
            (b.toInt() and HEX_MASK).toString(HEX_RADIX).padStart(HEX_PAD_WIDTH, '0')
        }
    }

    private const val MAX_STEM_LENGTH = 24
}
