package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.onprs.universitytoolbox.core.common.dispatcher.DispatcherProvider
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.core.common.result.DomainError
import io.github.onprs.universitytoolbox.core.network.RootHttpClient
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.NativeCoreGateway
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 外置动态混淆字形参考库（`secretfont_reference.bin.gz`，13.45 MiB）的状态快照。
 */
data class SecretFontAssetState(
    val isStatusReady: Boolean = true,
    val isDownloaded: Boolean = false,
    val isLoadedInMemory: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val errorMessage: String? = null,
)

/**
 * 管理外置字形参考库的按需下载、固定 SHA-256 完整性校验、原生引擎加载与内存释放。
 */
@Singleton
class SecretFontAssetManager internal constructor(
    private val context: Context,
    private val rootHttpClient: OkHttpClient,
    private val nativeGateway: NativeCoreGateway,
    private val preferencesRepository: StudyPreferencesRepository,
    private val dispatchers: DispatcherProvider,
    private val expectedSha256: String,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @RootHttpClient rootHttpClient: OkHttpClient,
        nativeGateway: NativeCoreGateway,
        preferencesRepository: StudyPreferencesRepository,
        dispatchers: DispatcherProvider,
    ) : this(
        context = context,
        rootHttpClient = rootHttpClient,
        nativeGateway = nativeGateway,
        preferencesRepository = preferencesRepository,
        dispatchers = dispatchers,
        expectedSha256 = EXPECTED_SHA256,
    )
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(SecretFontAssetState(isStatusReady = false))
    val state: StateFlow<SecretFontAssetState> = mutableState.asStateFlow()

    private val assetDir: File
        get() = File(context.noBackupFilesDir, ASSET_DIR_NAME)

    private val referenceFile: File
        get() = File(assetDir, REFERENCE_FILE_NAME)

    suspend fun refreshStatus(preserveError: String? = null): SecretFontAssetState = withContext(dispatchers.io) {
        if (mutableState.value.isDownloading) {
            return@withContext mutableState.value
        }
        mutex.withLock {
            refreshStatusLocked(preserveError)
        }
    }

    /** 确保参考库已下载、校验通过并加载到 Go 原生内核中。 */
    suspend fun ensureLoadedForQuiz(): AppResult<Unit> = mutex.withLock {
        withContext(dispatchers.io) {
            val status = refreshStatusLocked()
            if (status.isLoadedInMemory) {
                return@withContext AppResult.Success(Unit)
            }
            val file = referenceFile
            if (!file.isFile || file.length() == 0L) {
                return@withContext AppResult.Failure(
                    DomainError.NotFound("尚未下载测验字形参考库（约 13.5 MB），请先在「缓存与设置」中下载"),
                )
            }
            val actualHash = sha256File(file)
            if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
                file.delete()
                refreshStatusLocked()
                return@withContext AppResult.Failure(
                    DomainError.Security("本地字形参考库完整性校验失败，已清理损坏文件，请重新下载"),
                )
            }
            val loadRes = nativeGateway.loadSecretFontReferenceFile(file.absolutePath)
            val errMsg = (loadRes as? AppResult.Failure)?.error?.message
            refreshStatusLocked(preserveError = errMsg)
            loadRes
        }
    }

    /** 按需从指定或默认 HTTPS 地址下载字形参考库并校验固定 SHA-256；支持协程取消中断与临时文件清理。 */
    suspend fun downloadAndVerify(overrideUrl: String? = null): AppResult<Unit> = mutex.withLock {
        withContext(dispatchers.io) {
            val existingResult = reuseVerifiedLocalAssetIfReady(overrideUrl)
            if (existingResult != null) {
                return@withContext existingResult
            }
            val targetUrl = overrideUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: preferencesRepository.getCurrentSettings().secretFontDownloadUrl
            if (!targetUrl.startsWith("https://", ignoreCase = true)) {
                return@withContext AppResult.Failure(DomainError.Validation("字形参考库下载地址必须使用 HTTPS"))
            }

            mutableState.update { current ->
                current.copy(
                    isStatusReady = true,
                    isDownloading = true,
                    downloadProgress = 0f,
                    errorMessage = null,
                )
            }
            val tmpFile = File(assetDir.apply { mkdirs() }, "$REFERENCE_FILE_NAME.tmp")
            var finalError: String? = null
            try {
                val request = Request.Builder().url(targetUrl).get().build()
                val downloadHash = executeStreamingDownload(request, tmpFile)
                if (!downloadHash.equals(expectedSha256, ignoreCase = true)) {
                    finalError = "下载文件 SHA-256 校验不匹配，已中止安装"
                    return@withContext AppResult.Failure(DomainError.Security(finalError))
                }
                val dest = referenceFile
                if (dest.exists()) dest.delete()
                if (!tmpFile.renameTo(dest)) {
                    tmpFile.copyTo(dest, overwrite = true)
                    tmpFile.delete()
                }
                val loadRes = nativeGateway.loadSecretFontReferenceFile(dest.absolutePath)
                if (loadRes is AppResult.Failure) {
                    finalError = loadRes.error.message
                }
                mutableState.update { it.copy(downloadProgress = 1f) }
                loadRes
            } catch (err: IOException) {
                currentCoroutineContext().ensureActive()
                finalError = "字形参考库下载失败：${err.message ?: "网络异常"}"
                AppResult.Failure(DomainError.Network(finalError, cause = err))
            } catch (err: SecurityException) {
                finalError = "字形参考库下载异常：${err.message ?: "权限不足"}"
                AppResult.Failure(DomainError.Security(finalError, cause = err))
            } finally {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
                mutableState.update { current ->
                    current.copy(
                        isDownloading = false,
                        errorMessage = finalError,
                    )
                }
                withContext(NonCancellable) {
                    refreshStatusLocked(preserveError = finalError)
                }
            }
        }
    }

    /** 响应低内存或测验结束时主动释放 Go 侧约 18 MiB 解压参考库内存。 */
    suspend fun releaseMemory() = mutex.withLock {
        withContext(dispatchers.io) {
            nativeGateway.releaseSecretFontReference()
            refreshStatusLocked()
        }
    }

    /** 若当前参考库已加载至内存则释放；未加载时不触发原生库初始化。 */
    suspend fun releaseMemoryIfLoaded() {
        if (!mutableState.value.isLoadedInMemory) return
        releaseMemory()
    }

    /** 释放内存并删除磁盘中的参考库文件。 */
    suspend fun deleteLocalAsset() = mutex.withLock {
        withContext(dispatchers.io) {
            nativeGateway.releaseSecretFontReference()
            if (referenceFile.exists()) {
                referenceFile.delete()
            }
            refreshStatusLocked()
        }
    }

    private suspend fun reuseVerifiedLocalAssetIfReady(overrideUrl: String?): AppResult<Unit>? {
        if (!overrideUrl.isNullOrBlank()) return null
        val existingFile = referenceFile
        if (!existingFile.isFile || existingFile.length() <= 0L) return null
        if (!sha256File(existingFile).equals(expectedSha256, ignoreCase = true)) return null
        val status = refreshStatusLocked()
        if (status.isLoadedInMemory) {
            return AppResult.Success(Unit)
        }
        val loadRes = nativeGateway.loadSecretFontReferenceFile(existingFile.absolutePath)
        val errMsg = (loadRes as? AppResult.Failure)?.error?.message
        refreshStatusLocked(preserveError = errMsg)
        return loadRes
    }

    private suspend fun refreshStatusLocked(preserveError: String? = null): SecretFontAssetState {
        val file = referenceFile
        val exists = file.isFile && file.length() > 0L
        val nativeStatus = (nativeGateway.secretFontStatus() as? AppResult.Success)?.data
        val loaded = nativeStatus?.let { it.defaultLoaded || it.engineLoaded || it.embedded } ?: false
        val size = if (exists) file.length() else 0L
        mutableState.update { current ->
            current.copy(
                isStatusReady = true,
                isDownloaded = exists,
                isLoadedInMemory = loaded,
                fileSizeBytes = size,
                errorMessage = preserveError,
            )
        }
        return mutableState.value
    }

    private suspend fun executeStreamingDownload(request: Request, targetFile: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val call = rootHttpClient.newCall(request)
        val cancelReg = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                writeResponseToFile(response, targetFile, digest)
            }
        } finally {
            cancelReg?.dispose()
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }

    private fun writeResponseToFile(response: Response, targetFile: File, digest: MessageDigest) {
        if (!response.isSuccessful) {
            throw IOException("HTTP ${response.code}")
        }
        val totalLen = response.body.contentLength().takeIf { it > 0L } ?: EXPECTED_APPROX_BYTES
        response.body.byteStream().use { input ->
            targetFile.outputStream().use { output ->
                copyStreamWithDigest(input, output, digest, totalLen)
            }
        }
    }

    private fun copyStreamWithDigest(
        input: java.io.InputStream,
        output: java.io.OutputStream,
        digest: MessageDigest,
        totalLen: Long,
    ) {
        var downloaded = 0L
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            if (downloaded + read > MAX_DOWNLOAD_BYTES) {
                throw IOException("下载文件体积超出允许上限")
            }
            output.write(buffer, 0, read)
            digest.update(buffer, 0, read)
            downloaded += read
            val progress = (downloaded.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f)
            mutableState.update { it.copy(downloadProgress = progress) }
        }
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }

    companion object {
        const val ASSET_DIR_NAME = "chaoxing_study_assets"
        private const val REFERENCE_FILE_NAME = "secretfont_reference.bin.gz"
        const val EXPECTED_SHA256 = "0d56d8d61420b4e9f028c0f17bd89bb19b7ee3b56d7dacfa4a686480b1eec6e7"
        private const val EXPECTED_APPROX_BYTES = 14_104_053L
        private const val MAX_DOWNLOAD_BYTES = 32L * 1024L * 1024L
        private const val STREAM_BUFFER_SIZE = 32 * 1024
    }
}
