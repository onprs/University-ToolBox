package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.schoolrun.api.SchoolRunNavKey
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SchoolRunRecordDetailUiState(
    val isLoading: Boolean = true,
    val record: SunshineRunRecordDto? = null,
    val errorMessage: String? = null,
    val isDeleting: Boolean = false,
    val deletedSuccessfully: Boolean = false,
    val statusMessage: SchoolRunUiText? = null,
)

@HiltViewModel(assistedFactory = SchoolRunRecordDetailViewModel.Factory::class)
class SchoolRunRecordDetailViewModel @AssistedInject constructor(
    @Assisted private val navKey: SchoolRunNavKey.RecordDetail,
    private val repository: SchoolRunRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SchoolRunRecordDetailUiState())
    val uiState: StateFlow<SchoolRunRecordDetailUiState> = _uiState.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            when (val res = repository.fetchRecordDetail(navKey.accountId, navKey.recordId)) {
                is AppResult.Success -> _uiState.update {
                    it.copy(isLoading = false, record = res.data, errorMessage = null)
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = res.error.message)
                }
            }
        }
    }

    fun deleteRecord() {
        if (_uiState.value.isDeleting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isDeleting = true) }
            when (val res = repository.deleteRecordsSafely(navKey.accountId, listOf(navKey.recordId))) {
                is AppResult.Success -> {
                    val summary = res.data
                    val done = summary.deletedCount > 0 || summary.alreadyGoneCount > 0
                    _uiState.update {
                        it.copy(
                            isDeleting = false,
                            deletedSuccessfully = done,
                            statusMessage = SchoolRunUiText.Resource(
                                R.string.schoolrun_delete_done_msg,
                                listOf(
                                    summary.deletedCount,
                                    summary.alreadyGoneCount,
                                    summary.skippedForeignCount,
                                ),
                            ),
                        )
                    }
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(isDeleting = false, statusMessage = SchoolRunUiText.Plain(res.error.message))
                }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    @AssistedFactory
    interface Factory {
        fun create(navKey: SchoolRunNavKey.RecordDetail): SchoolRunRecordDetailViewModel
    }
}
