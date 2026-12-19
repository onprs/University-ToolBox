package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuDiscoveredModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuModelDraft
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TikuModelsUiState(
    val models: List<TikuModelEntity> = emptyList(),
    val discoveredModels: List<TikuDiscoveredModel> = emptyList(),
    val isDiscovering: Boolean = false,
    val busyModelId: String? = null,
    val pendingFunctionalTestModelId: String? = null,
    val statusMessage: String? = null,
)

@HiltViewModel
class TikuModelsViewModel @Inject constructor(private val tikuRepository: TikuRepository) : ViewModel() {

    private val discoveredModels = MutableStateFlow<List<TikuDiscoveredModel>>(emptyList())
    private val isDiscovering = MutableStateFlow(false)
    private val busyModelId = MutableStateFlow<String?>(null)
    private val pendingFunctionalTestModelId = MutableStateFlow<String?>(null)
    private val statusMessage = MutableStateFlow<String?>(null)

    private val auxFlow = combine(
        discoveredModels,
        isDiscovering,
        busyModelId,
    ) { discovered, discovering, busyId ->
        Triple(discovered, discovering, busyId)
    }

    val uiState: StateFlow<TikuModelsUiState> = combine(
        tikuRepository.observeModels(),
        auxFlow,
        pendingFunctionalTestModelId,
        statusMessage,
    ) { models, (discovered, discovering, busyId), pendingTestId, message ->
        TikuModelsUiState(
            models = models,
            discoveredModels = discovered,
            isDiscovering = discovering,
            busyModelId = busyId,
            pendingFunctionalTestModelId = pendingTestId,
            statusMessage = message,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = TikuModelsUiState(),
    )

    fun saveModel(draft: TikuModelDraft, onSaved: () -> Unit) {
        viewModelScope.launch {
            when (val res = tikuRepository.saveModel(draft)) {
                is AppResult.Success -> {
                    statusMessage.value = "模型已保存"
                    discoveredModels.value = emptyList()
                    onSaved()
                }

                is AppResult.Failure -> statusMessage.value = res.error.message
            }
        }
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            tikuRepository.deleteModel(modelId)
            statusMessage.value = "模型已删除"
        }
    }

    fun assignSlotRole(modelId: String, role: String) {
        viewModelScope.launch {
            tikuRepository.assignSlotRole(modelId, role)
        }
    }

    fun setModelDisabled(modelId: String, disabled: Boolean) {
        viewModelScope.launch {
            tikuRepository.setModelDisabled(modelId, disabled)
        }
    }

    fun discoverModels(
        protocol: String,
        baseUrl: String,
        apiKey: String,
        vendor: String,
        allowLoopback: Boolean,
        allowPrivateLan: Boolean,
        existingModelId: String? = null,
    ) {
        if (isDiscovering.value) return
        viewModelScope.launch {
            isDiscovering.value = true
            statusMessage.value = null
            val res = tikuRepository.discoverModels(
                protocol = protocol,
                baseUrl = baseUrl,
                apiKey = apiKey,
                vendor = vendor,
                allowLoopback = allowLoopback,
                allowPrivateLan = allowPrivateLan,
                existingModelId = existingModelId,
            )
            when (res) {
                is AppResult.Success -> {
                    discoveredModels.value = res.data
                    statusMessage.value = "已发现 ${res.data.size} 个可用模型"
                }

                is AppResult.Failure -> statusMessage.value = res.error.message
            }
            isDiscovering.value = false
        }
    }

    fun checkReachability(
        protocol: String,
        baseUrl: String,
        apiKey: String,
        allowLoopback: Boolean,
        allowPrivateLan: Boolean,
        existingModelId: String? = null,
    ) {
        if (isDiscovering.value) return
        viewModelScope.launch {
            isDiscovering.value = true
            statusMessage.value = null
            val res = tikuRepository.checkReachability(
                protocol = protocol,
                baseUrl = baseUrl,
                apiKey = apiKey,
                allowLoopback = allowLoopback,
                allowPrivateLan = allowPrivateLan,
                existingModelId = existingModelId,
            )
            when (res) {
                is AppResult.Success -> {
                    statusMessage.value = if (res.data) "服务地址连通正常（0 Token）" else "服务地址不可达"
                }

                is AppResult.Failure -> statusMessage.value = res.error.message
            }
            isDiscovering.value = false
        }
    }

    fun testConnectivity(modelId: String) {
        if (busyModelId.value != null) return
        viewModelScope.launch {
            busyModelId.value = modelId
            when (val res = tikuRepository.testModel(modelId, kind = TEST_KIND_CONNECTIVITY, confirmCost = false)) {
                is AppResult.Success -> {
                    statusMessage.value = if (res.data.reachable) {
                        "连通性测试通过（${res.data.latencyMs} ms，0 Token）"
                    } else {
                        "端点不可达：${res.data.errorCode}"
                    }
                }

                is AppResult.Failure -> statusMessage.value = res.error.message
            }
            busyModelId.value = null
        }
    }

    fun requestFunctionalTest(modelId: String) {
        pendingFunctionalTestModelId.value = modelId
    }

    fun dismissFunctionalTest() {
        pendingFunctionalTestModelId.value = null
    }

    fun confirmFunctionalTest() {
        val modelId = pendingFunctionalTestModelId.value ?: return
        pendingFunctionalTestModelId.value = null
        if (busyModelId.value != null) return
        viewModelScope.launch {
            busyModelId.value = modelId
            when (val res = tikuRepository.testModel(modelId, kind = TEST_KIND_FUNCTIONAL, confirmCost = true)) {
                is AppResult.Success -> {
                    val tokens = res.data.usage?.totalTokens ?: 0L
                    statusMessage.value = if (res.data.functional) {
                        "功能性测试通过（${res.data.latencyMs} ms，消耗 $tokens Token）"
                    } else {
                        "功能性测试未通过：${res.data.errorCode}"
                    }
                }

                is AppResult.Failure -> statusMessage.value = res.error.message
            }
            busyModelId.value = null
        }
    }

    fun clearDiscovered() {
        discoveredModels.value = emptyList()
    }

    fun clearMessage() {
        statusMessage.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val TEST_KIND_CONNECTIVITY = "connectivity"
        const val TEST_KIND_FUNCTIONAL = "functional"
    }
}
