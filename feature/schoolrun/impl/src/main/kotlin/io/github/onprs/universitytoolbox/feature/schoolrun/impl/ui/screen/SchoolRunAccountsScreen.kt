package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.local.SchoolRunAccountEntity
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolOptionDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components.backendPresetLabel
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunAccountsUiState
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel.SchoolRunAccountsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchoolRunAccountsScreen(viewModel: SchoolRunAccountsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var accountPendingDelete by remember { mutableStateOf<SchoolRunAccountEntity?>(null) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (msg != null) {
            val resolved = msg.resolve(context)
            if (resolved.isNotBlank()) {
                snackbarHostState.showSnackbar(resolved)
            }
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = { SchoolRunAccountsTopBar(onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
        ) {
            item(key = "login_card") {
                AccountLoginCard(state = state, viewModel = viewModel)
            }
            if (state.accounts.isNotEmpty()) {
                item(key = "saved_header") {
                    ToolboxSectionHeader(title = stringResource(R.string.schoolrun_accounts_saved_header))
                }
                items(state.accounts, key = { it.id }) { account ->
                    SavedSchoolRunAccountCard(
                        account = account,
                        isRefreshing = state.refreshingAccountId == account.id,
                        onSelect = { viewModel.selectAccount(account.id) },
                        onRefresh = { viewModel.refreshAccountSession(account.id) },
                        onDelete = { accountPendingDelete = account },
                    )
                }
            }
        }
    }

    accountPendingDelete?.let { target ->
        RemoveAccountDialog(
            target = target,
            onDismiss = { accountPendingDelete = null },
            onConfirm = {
                viewModel.removeAccount(target.id)
                accountPendingDelete = null
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SchoolRunAccountsTopBar(onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.schoolrun_accounts_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.schoolrun_nav_back),
                )
            }
        },
    )
}

@Composable
private fun RemoveAccountDialog(target: SchoolRunAccountEntity, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schoolrun_accounts_remove_confirm_title)) },
        text = {
            Text(
                stringResource(
                    R.string.schoolrun_accounts_remove_confirm_msg,
                    "${target.displayName} (${target.studentNo})",
                ),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schoolrun_common_cancel)) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.schoolrun_accounts_remove)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountLoginCard(state: SchoolRunAccountsUiState, viewModel: SchoolRunAccountsViewModel) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(title = stringResource(R.string.schoolrun_accounts_server_section))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                PresetChip(state.selectedPreset, SchoolRunBackendPreset.V1, R.string.schoolrun_backend_v1) {
                    viewModel.selectBackendPreset(SchoolRunBackendPreset.V1)
                }
                PresetChip(state.selectedPreset, SchoolRunBackendPreset.V2, R.string.schoolrun_backend_v2) {
                    viewModel.selectBackendPreset(SchoolRunBackendPreset.V2)
                }
                PresetChip(state.selectedPreset, SchoolRunBackendPreset.CUSTOM, R.string.schoolrun_backend_custom) {
                    viewModel.selectBackendPreset(SchoolRunBackendPreset.CUSTOM)
                }
            }
            if (state.selectedPreset == SchoolRunBackendPreset.CUSTOM) {
                OutlinedTextField(
                    value = state.customPeBaseUrl,
                    onValueChange = { viewModel.updateCustomUrls(peBaseUrl = it) },
                    label = { Text(stringResource(R.string.schoolrun_accounts_custom_pe_label)) },
                    placeholder = { Text(stringResource(R.string.schoolrun_accounts_custom_pe_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = state.customWhfBaseUrl,
                    onValueChange = { viewModel.updateCustomUrls(whfBaseUrl = it) },
                    label = { Text(stringResource(R.string.schoolrun_accounts_custom_whf_label)) },
                    placeholder = { Text(stringResource(R.string.schoolrun_accounts_custom_whf_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SchoolSelectorSection(state = state, viewModel = viewModel)
            OutlinedTextField(
                value = state.studentNo,
                onValueChange = { viewModel.updateCredentials(studentNo = it) },
                label = { Text(stringResource(R.string.schoolrun_accounts_student_no_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.password,
                onValueChange = { viewModel.updateCredentials(password = it) },
                label = { Text(stringResource(R.string.schoolrun_accounts_password_label)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = viewModel::login,
                enabled = !state.isLoggingIn,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val btnRes = if (state.isLoggingIn) {
                    R.string.schoolrun_accounts_signing_in
                } else {
                    R.string.schoolrun_accounts_login_button
                }
                Text(stringResource(btnRes))
            }
        }
    }
}

@Composable
private fun SchoolSelectorSection(state: SchoolRunAccountsUiState, viewModel: SchoolRunAccountsViewModel) {
    OutlinedTextField(
        value = state.schoolQuery,
        onValueChange = viewModel::updateSchoolQuery,
        label = { Text(stringResource(R.string.schoolrun_accounts_school_label)) },
        placeholder = { Text(stringResource(R.string.schoolrun_accounts_school_hint)) },
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.schoolQuery.isNotEmpty()) {
                    IconButton(onClick = viewModel::clearSchoolSelection) {
                        Icon(
                            imageVector = Icons.Outlined.Clear,
                            contentDescription = stringResource(R.string.schoolrun_common_clear),
                        )
                    }
                }
                IconButton(
                    onClick = { viewModel.loadSchools(showToast = true) },
                    enabled = !state.isLoadingSchools,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.schoolrun_accounts_load_schools),
                    )
                }
            }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (state.schoolsError != null) {
        Text(
            text = state.schoolsError,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    } else if (state.selectedSchool == null && state.filteredSchools.isNotEmpty()) {
        SchoolSuggestionBox(
            schools = state.filteredSchools,
            onSelect = viewModel::selectSchool,
        )
    } else if (state.selectedSchool == null) {
        Text(
            text = stringResource(R.string.schoolrun_accounts_school_auto),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SchoolSuggestionBox(schools: List<SchoolOptionDto>, onSelect: (SchoolOptionDto) -> Unit) {
    Surface(
        tonalElevation = ToolboxSpacing.extraSmall,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            schools.take(MAX_VISIBLE_SCHOOLS).forEachIndexed { idx, item ->
                if (idx > 0) HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(item) }
                        .padding(ToolboxSpacing.small),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(item.schoolName, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun PresetChip(
    selected: SchoolRunBackendPreset,
    target: SchoolRunBackendPreset,
    labelRes: Int,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected == target,
        onClick = onClick,
        label = { Text(stringResource(labelRes)) },
    )
}

@Composable
private fun SavedSchoolRunAccountCard(
    account: SchoolRunAccountEntity,
    isRefreshing: Boolean,
    onSelect: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${account.displayName} (${account.studentNo})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "${account.schoolName} · ${backendPresetLabel(account.backendPreset)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (account.isSelected) {
                    ToolboxStatusBadge(
                        text = stringResource(R.string.schoolrun_accounts_active_badge),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!account.isSelected) {
                    FilledTonalButton(onClick = onSelect) {
                        Text(stringResource(R.string.schoolrun_accounts_switch))
                    }
                }
                OutlinedButton(onClick = onRefresh, enabled = !isRefreshing) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null)
                    Text(
                        text = stringResource(R.string.schoolrun_accounts_refresh_token),
                        modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.schoolrun_accounts_remove),
                    )
                }
            }
        }
    }
}

private const val MAX_VISIBLE_SCHOOLS = 6
