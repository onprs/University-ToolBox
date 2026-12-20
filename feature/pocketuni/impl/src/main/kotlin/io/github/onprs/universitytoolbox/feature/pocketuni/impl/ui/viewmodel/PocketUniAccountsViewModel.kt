package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.onprs.universitytoolbox.core.common.result.AppResult
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniAccountRepository
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniGrabCoordinator
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.domain.PocketUniLoginOutcome
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MobileVerificationNotice(val phone: String, val username: String, val message: String)

data class PocketUniAccountsUiState(
    val accounts: List<PocketUniAccountEntity> = emptyList(),
    val schoolQuery: String = "",
    val schoolSuggestions: List<PuSchoolDto> = emptyList(),
    val selectedSchool: PuSchoolDto? = null,
    val hasSearchedSchools: Boolean = false,
    val isLoadingSchools: Boolean = false,
    val schoolsError: PocketUniUiText? = null,
    val username: String = "",
    val password: String = "",
    val isLoggingIn: Boolean = false,
    val mobileVerificationNotice: MobileVerificationNotice? = null,
    val statusMessage: PocketUniUiText? = null,
)

@HiltViewModel
class PocketUniAccountsViewModel @Inject constructor(
    private val accountRepository: PocketUniAccountRepository,
    private val grabCoordinator: PocketUniGrabCoordinator,
) : ViewModel() {
    private val mutableUiState = MutableStateFlow(PocketUniAccountsUiState())
    val uiState: StateFlow<PocketUniAccountsUiState> = mutableUiState.asStateFlow()

    private var schoolSearchJob: Job? = null

    init {
        viewModelScope.launch {
            accountRepository.observeAccounts().collectLatest { list ->
                mutableUiState.update { it.copy(accounts = list) }
            }
        }
        viewModelScope.launch {
            accountRepository.prefetchSchools()
        }
    }

    fun updateSchoolQuery(query: String) {
        if (query.isBlank()) {
            schoolSearchJob?.cancel()
            mutableUiState.update { cur ->
                cur.copy(
                    schoolQuery = query,
                    selectedSchool = null,
                    schoolSuggestions = emptyList(),
                    hasSearchedSchools = false,
                    isLoadingSchools = false,
                    schoolsError = null,
                )
            }
            return
        }
        val keepSelected = mutableUiState.value.selectedSchool?.takeIf { it.name == query }
        mutableUiState.update { cur ->
            cur.copy(
                schoolQuery = query,
                selectedSchool = keepSelected,
                schoolSuggestions = if (keepSelected != null) emptyList() else cur.schoolSuggestions,
                hasSearchedSchools = if (keepSelected != null) false else cur.hasSearchedSchools,
                schoolsError = null,
            )
        }
        if (keepSelected == null) {
            searchSchools(query, forceRefresh = false)
        }
    }

    fun clearSchoolQuery() {
        updateSchoolQuery("")
    }

    fun retrySchoolSearch() {
        val query = mutableUiState.value.schoolQuery
        if (query.isBlank()) return
        searchSchools(query, forceRefresh = true)
    }

    fun selectSchool(school: PuSchoolDto) {
        schoolSearchJob?.cancel()
        mutableUiState.update {
            it.copy(
                selectedSchool = school,
                schoolQuery = school.name,
                schoolSuggestions = emptyList(),
                hasSearchedSchools = false,
                schoolsError = null,
                isLoadingSchools = false,
            )
        }
    }

    fun updateCredentials(username: String? = null, password: String? = null) {
        mutableUiState.update { cur ->
            cur.copy(
                username = username ?: cur.username,
                password = password ?: cur.password,
            )
        }
    }

    fun login() {
        val state = mutableUiState.value
        val school = state.selectedSchool ?: state.schoolSuggestions.firstOrNull {
            it.name.equals(state.schoolQuery.trim(), ignoreCase = true)
        }
        if (school == null) {
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_error_select_school))
            }
            return
        }
        if (state.username.isBlank() || state.password.isEmpty()) {
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_error_enter_credentials))
            }
            return
        }
        viewModelScope.launch {
            mutableUiState.update { it.copy(isLoggingIn = true, statusMessage = null) }
            when (val outcome = accountRepository.login(school, state.username, state.password)) {
                is PocketUniLoginOutcome.Success -> mutableUiState.update {
                    it.copy(
                        isLoggingIn = false,
                        password = "",
                        statusMessage = PocketUniUiText.Resource(
                            R.string.pocketuni_msg_login_success,
                            listOf(outcome.account.realName),
                        ),
                    )
                }
                is PocketUniLoginOutcome.MobileVerificationRequired -> mutableUiState.update {
                    it.copy(
                        isLoggingIn = false,
                        mobileVerificationNotice = MobileVerificationNotice(
                            phone = outcome.phone,
                            username = outcome.username,
                            message = outcome.message,
                        ),
                    )
                }
                is PocketUniLoginOutcome.Failure -> mutableUiState.update {
                    it.copy(isLoggingIn = false, statusMessage = outcome.error.toUiText())
                }
            }
        }
    }

    fun selectAccount(accountId: String) {
        viewModelScope.launch {
            accountRepository.selectAccount(accountId)
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_msg_account_switched))
            }
        }
    }

    fun removeAccount(accountId: String) {
        viewModelScope.launch {
            grabCoordinator.stopTasksForAccount(accountId)
            accountRepository.removeAccount(accountId)
            mutableUiState.update {
                it.copy(statusMessage = PocketUniUiText.Resource(R.string.pocketuni_msg_account_removed))
            }
        }
    }

    fun dismissMobileVerificationNotice() {
        mutableUiState.update { it.copy(mobileVerificationNotice = null) }
    }

    fun clearMessage() {
        mutableUiState.update { it.copy(statusMessage = null) }
    }

    private fun searchSchools(keyword: String, forceRefresh: Boolean) {
        if (keyword.isBlank()) return
        schoolSearchJob?.cancel()
        schoolSearchJob = viewModelScope.launch {
            mutableUiState.update { it.copy(isLoadingSchools = true, schoolsError = null) }
            when (val res = accountRepository.searchSchools(keyword, forceRefresh = forceRefresh)) {
                is AppResult.Success -> mutableUiState.update { cur ->
                    if (cur.schoolQuery != keyword || cur.selectedSchool != null) return@update cur
                    cur.copy(
                        schoolSuggestions = res.data.take(MAX_SCHOOL_SUGGESTIONS),
                        hasSearchedSchools = true,
                        isLoadingSchools = false,
                        schoolsError = null,
                    )
                }
                is AppResult.Failure -> mutableUiState.update { cur ->
                    if (cur.schoolQuery != keyword || cur.selectedSchool != null) return@update cur
                    cur.copy(
                        schoolSuggestions = emptyList(),
                        hasSearchedSchools = false,
                        isLoadingSchools = false,
                        schoolsError = res.error.toUiText(),
                    )
                }
            }
        }
    }

    private companion object {
        const val MAX_SCHOOL_SUGGESTIONS = 12
    }
}
