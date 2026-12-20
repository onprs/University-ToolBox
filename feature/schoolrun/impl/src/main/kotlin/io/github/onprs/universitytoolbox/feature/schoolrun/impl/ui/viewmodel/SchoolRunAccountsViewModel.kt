package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolOptionDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunEndpointConfig
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain.SchoolRunAccountRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SchoolRunAccountsUiState(
    val accounts: List<SchoolRunAccountEntity> = emptyList(),
    val selectedPreset: SchoolRunBackendPreset = SchoolRunBackendPreset.V1,
    val customPeBaseUrl: String = "",
    val customWhfBaseUrl: String = "",
    val availableSchools: List<SchoolOptionDto> = emptyList(),
    val schoolQuery: String = "",
    val selectedSchool: SchoolOptionDto? = null,
    val isLoadingSchools: Boolean = false,
    val schoolsError: String? = null,
    val studentNo: String = "",
    val password: String = "",
    val isLoggingIn: Boolean = false,
    val refreshingAccountId: String? = null,
    val statusMessage: SchoolRunUiText? = null,
) {
    val filteredSchools: List<SchoolOptionDto>
        get() {
            val q = schoolQuery.trim()
            if (q.isEmpty()) return availableSchools
            return availableSchools.filter { school ->
                school.schoolName.contains(q, ignoreCase = true) ||
                    school.schoolId.contains(q, ignoreCase = true)
            }
        }

    fun buildEndpointConfig(): SchoolRunEndpointConfig = SchoolRunEndpointConfig.fromPreset(
        preset = selectedPreset,
        customPeBaseUrl = customPeBaseUrl,
        customWhfBaseUrl = customWhfBaseUrl,
    )
}

@HiltViewModel
class SchoolRunAccountsViewModel @Inject constructor(private val accountRepository: SchoolRunAccountRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(SchoolRunAccountsUiState())
    val uiState: StateFlow<SchoolRunAccountsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            accountRepository.observeAccounts().collect { list ->
                _uiState.update { it.copy(accounts = list) }
            }
        }
        loadSchools(showToast = false)
    }

    fun selectBackendPreset(preset: SchoolRunBackendPreset) {
        _uiState.update {
            it.copy(
                selectedPreset = preset,
                availableSchools = emptyList(),
                selectedSchool = null,
                schoolsError = null,
            )
        }
        if (preset != SchoolRunBackendPreset.CUSTOM) {
            loadSchools(showToast = false)
        }
    }

    fun updateCustomUrls(peBaseUrl: String? = null, whfBaseUrl: String? = null) {
        _uiState.update {
            it.copy(
                customPeBaseUrl = peBaseUrl ?: it.customPeBaseUrl,
                customWhfBaseUrl = whfBaseUrl ?: it.customWhfBaseUrl,
            )
        }
    }

    fun loadSchools(showToast: Boolean = true) {
        val endpoint = _uiState.value.buildEndpointConfig()
        if (endpoint.normalizedPeBaseUrl.isBlank()) {
            _uiState.update { it.copy(schoolsError = "请先填写有效的 PE 接口地址") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingSchools = true, schoolsError = null) }
            when (val res = accountRepository.fetchSchools(endpoint)) {
                is AppResult.Success -> _uiState.update { state ->
                    state.copy(
                        isLoadingSchools = false,
                        availableSchools = res.data,
                        schoolsError = null,
                        statusMessage = if (showToast) {
                            SchoolRunUiText.Resource(R.string.schoolrun_accounts_schools_loaded, listOf(res.data.size))
                        } else {
                            state.statusMessage
                        },
                    )
                }

                is AppResult.Failure -> _uiState.update { state ->
                    state.copy(
                        isLoadingSchools = false,
                        schoolsError = res.error.message,
                    )
                }
            }
        }
    }

    fun updateSchoolQuery(query: String) {
        _uiState.update { state ->
            val keepSelected = state.selectedSchool?.takeIf { it.schoolName == query }
            state.copy(schoolQuery = query, selectedSchool = keepSelected)
        }
    }

    fun selectSchool(school: SchoolOptionDto?) {
        _uiState.update {
            it.copy(
                selectedSchool = school,
                schoolQuery = school?.schoolName.orEmpty(),
            )
        }
    }

    fun clearSchoolSelection() {
        _uiState.update { it.copy(selectedSchool = null, schoolQuery = "") }
    }

    fun updateCredentials(studentNo: String? = null, password: String? = null) {
        _uiState.update {
            it.copy(
                studentNo = studentNo ?: it.studentNo,
                password = password ?: it.password,
            )
        }
    }

    fun login() {
        val snapshot = _uiState.value
        if (snapshot.isLoggingIn) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingIn = true) }
            val result = accountRepository.loginAndSave(
                endpoint = snapshot.buildEndpointConfig(),
                studentNo = snapshot.studentNo,
                password = snapshot.password,
                selectedSchool = snapshot.selectedSchool,
            )
            when (result) {
                is AppResult.Success -> _uiState.update {
                    it.copy(
                        isLoggingIn = false,
                        password = "",
                        statusMessage = SchoolRunUiText.Resource(
                            R.string.schoolrun_accounts_login_success,
                            listOf(result.data.displayName, result.data.schoolName),
                        ),
                    )
                }

                is AppResult.Failure -> _uiState.update {
                    it.copy(
                        isLoggingIn = false,
                        statusMessage = SchoolRunUiText.Plain(result.error.message),
                    )
                }
            }
        }
    }

    fun selectAccount(accountId: String) {
        viewModelScope.launch {
            accountRepository.selectAccount(accountId)
        }
    }

    fun refreshAccountSession(accountId: String) {
        if (_uiState.value.refreshingAccountId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(refreshingAccountId = accountId) }
            val message = when (val res = accountRepository.refreshSession(accountId)) {
                is AppResult.Success -> SchoolRunUiText.Resource(R.string.schoolrun_accounts_refresh_success)
                is AppResult.Failure -> SchoolRunUiText.Plain(res.error.message)
            }
            _uiState.update { it.copy(refreshingAccountId = null, statusMessage = message) }
        }
    }

    fun removeAccount(accountId: String) {
        viewModelScope.launch {
            accountRepository.removeAccount(accountId)
            _uiState.update {
                it.copy(statusMessage = SchoolRunUiText.Resource(R.string.schoolrun_accounts_removed))
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}
