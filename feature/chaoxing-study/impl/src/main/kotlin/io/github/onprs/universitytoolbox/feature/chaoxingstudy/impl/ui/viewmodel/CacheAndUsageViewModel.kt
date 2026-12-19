package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.StudyNativeErrorCodec
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPreferencesRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetManager
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuUsageSummary
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CacheAndUsageUiState(
    val usageSummary: TikuUsageSummary = TikuUsageSummary(),
    val cacheEntries: List<TikuCacheEntryEntity> = emptyList(),
    val cacheFilter: String = "",
    val settings: StudyRuntimeSettings = StudyRuntimeSettings(),
    val secretFontState: SecretFontAssetState = SecretFontAssetState(isStatusReady = false),
    val statusMessage: String? = null,
) {
    val filteredCacheEntries: List<TikuCacheEntryEntity>
        get() {
            val q = cacheFilter.trim()
            if (q.isEmpty()) return cacheEntries
            return cacheEntries.filter { entry ->
                entry.questionTitle.contains(q, ignoreCase = true) ||
                    entry.answer.contains(q, ignoreCase = true)
            }
        }
}

@HiltViewModel
class CacheAndUsageViewModel @Inject constructor(
    private val tikuRepository: TikuRepository,
    private val preferencesRepository: StudyPreferencesRepository,
    private val planCoordinator: StudyPlanCoordinator,
    private val secretFontAssetManager: SecretFontAssetManager,
) : ViewModel() {

    private val cacheFilter = MutableStateFlow("")
    private val statusMessage = MutableStateFlow<String?>(null)
    private var downloadFontJob: Job? = null

    private val repoFlow = combine(
        tikuRepository.observeUsageSummary(),
        tikuRepository.observeActiveCache(),
        preferencesRepository.settings,
        secretFontAssetManager.state,
    ) { usage, entries, settings, fontState ->
        CacheAndUsageUiState(
            usageSummary = usage,
            cacheEntries = entries,
            settings = settings,
            secretFontState = fontState,
        )
    }

    val uiState: StateFlow<CacheAndUsageUiState> = combine(
        repoFlow,
        cacheFilter,
        statusMessage,
    ) { base, filter, message ->
        base.copy(
            cacheFilter = filter,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = CacheAndUsageUiState(),
    )

    init {
        viewModelScope.launch {
            secretFontAssetManager.refreshStatus()
        }
    }

    fun updateCacheFilter(query: String) {
        cacheFilter.value = query
    }

    fun invalidateCacheEntry(entryId: String) {
        viewModelScope.launch {
            val ok = tikuRepository.invalidateCacheEntry(entryId, reason = "user_manual")
            statusMessage.value = if (ok) "已失效该条缓存及关联音频转写" else "缓存条目已失效"
        }
    }

    fun purgeExpiredCache() {
        viewModelScope.launch {
            tikuRepository.purgeExpiredCache()
            statusMessage.value = "已清理过期缓存"
        }
    }

    fun saveRuntimeSettings(updated: StudyRuntimeSettings) {
        viewModelScope.launch {
            when (val res = planCoordinator.updateRuntimeSettings(updated)) {
                is AppResult.Success -> statusMessage.value = "执行设置已保存并立即生效"
                is AppResult.Failure -> statusMessage.value = StudyNativeErrorCodec.decode(res.error.message).detail
            }
        }
    }

    fun resetRuntimeSettings() {
        saveRuntimeSettings(StudyRuntimeSettings())
    }

    fun downloadSecretFont() {
        if (downloadFontJob?.isActive == true) return
        downloadFontJob = viewModelScope.launch {
            statusMessage.value = null
            when (val res = secretFontAssetManager.downloadAndVerify()) {
                is AppResult.Success -> statusMessage.value = "测验字体参考库已下载并校验就绪"
                is AppResult.Failure -> statusMessage.value = res.error.message
            }
        }
    }

    fun releaseSecretFontMemory() {
        viewModelScope.launch {
            secretFontAssetManager.releaseMemory()
            statusMessage.value = "已释放参考库内存"
        }
    }

    fun deleteSecretFontAsset() {
        viewModelScope.launch {
            secretFontAssetManager.deleteLocalAsset()
            statusMessage.value = "已删除本地参考库文件"
        }
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}
