package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.DeleteOutline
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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.local.PocketUniAccountEntity
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniAccountsUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniAccountsViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketUniAccountsScreen(viewModel: PocketUniAccountsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var accountPendingDelete by remember { mutableStateOf<PocketUniAccountEntity?>(null) }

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
        topBar = { AccountsTopBar(onBack = onBack) },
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
                AccountLoginFormCard(state = state, viewModel = viewModel)
            }
            if (state.accounts.isNotEmpty()) {
                item(key = "saved_header") {
                    ToolboxSectionHeader(title = stringResource(R.string.pocketuni_accounts_saved_header))
                }
                items(state.accounts, key = { it.id }) { account ->
                    SavedAccountCard(
                        account = account,
                        isCalibrating = state.calibratingAccountId == account.id,
                        onSelect = { viewModel.selectAccount(account.id) },
                        onCalibrate = { viewModel.calibrateClock(account.id) },
                        onDelete = { accountPendingDelete = account },
                    )
                }
            }
        }
    }

    AccountDialogs(
        state = state,
        accountPendingDelete = accountPendingDelete,
        onDismissMobile = viewModel::dismissMobileVerificationNotice,
        onDismissDelete = { accountPendingDelete = null },
        onConfirmDelete = { target ->
            viewModel.removeAccount(target.id)
            accountPendingDelete = null
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AccountsTopBar(onBack: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.pocketuni_accounts_title)) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.pocketuni_nav_back),
                )
            }
        },
    )
}

@Composable
private fun AccountDialogs(
    state: PocketUniAccountsUiState,
    accountPendingDelete: PocketUniAccountEntity?,
    onDismissMobile: () -> Unit,
    onDismissDelete: () -> Unit,
    onConfirmDelete: (PocketUniAccountEntity) -> Unit,
) {
    state.mobileVerificationNotice?.let { notice ->
        AlertDialog(
            onDismissRequest = onDismissMobile,
            title = { Text(stringResource(R.string.pocketuni_accounts_mobile_verify_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.pocketuni_accounts_mobile_verify_desc,
                        notice.username,
                        notice.phone.ifBlank { "-" },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = onDismissMobile) { Text(stringResource(R.string.pocketuni_common_confirm)) }
            },
        )
    }

    accountPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissDelete,
            title = { Text(stringResource(R.string.pocketuni_accounts_remove_confirm_title)) },
            text = { Text(stringResource(R.string.pocketuni_accounts_remove_confirm_msg, target.realName)) },
            dismissButton = {
                TextButton(onClick = onDismissDelete) { Text(stringResource(R.string.pocketuni_common_cancel)) }
            },
            confirmButton = {
                TextButton(onClick = { onConfirmDelete(target) }) {
                    Text(stringResource(R.string.pocketuni_accounts_remove))
                }
            },
        )
    }
}

@Composable
private fun AccountLoginFormCard(state: PocketUniAccountsUiState, viewModel: PocketUniAccountsViewModel) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            OutlinedTextField(
                value = state.schoolQuery,
                onValueChange = viewModel::updateSchoolQuery,
                label = { Text(stringResource(R.string.pocketuni_accounts_school_label)) },
                placeholder = { Text(stringResource(R.string.pocketuni_accounts_school_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.selectedSchool == null && state.schoolsError != null) {
                PaginationErrorRow(
                    message = state.schoolsError.asString(),
                    onRetry = viewModel::retrySchoolSearch,
                )
            }
            if (state.selectedSchool == null && state.schoolSuggestions.isNotEmpty()) {
                SchoolSuggestionList(state = state, onSelect = viewModel::selectSchool)
            }
            OutlinedTextField(
                value = state.username,
                onValueChange = { viewModel.updateCredentials(username = it) },
                label = { Text(stringResource(R.string.pocketuni_accounts_username_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.password,
                onValueChange = { viewModel.updateCredentials(password = it) },
                label = { Text(stringResource(R.string.pocketuni_accounts_password_label)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            DeviceSelectorRow(
                selectedDevice = state.device,
                onSelect = { viewModel.updateCredentials(device = it) },
            )
            Button(
                onClick = viewModel::login,
                enabled = !state.isLoggingIn,
                modifier = Modifier.fillMaxWidth(),
            ) {
                val btnRes = if (state.isLoggingIn) {
                    R.string.pocketuni_accounts_signing_in
                } else {
                    R.string.pocketuni_accounts_login_button
                }
                Text(text = stringResource(btnRes))
            }
        }
    }
}

@Composable
private fun SchoolSuggestionList(
    state: PocketUniAccountsUiState,
    onSelect: (io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuSchoolDto) -> Unit,
) {
    Surface(
        tonalElevation = ToolboxSpacing.extraSmall,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            state.schoolSuggestions.take(MAX_VISIBLE_SCHOOLS).forEachIndexed { idx, school ->
                if (idx > 0) HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(school) }
                        .padding(ToolboxSpacing.small),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(school.name, style = MaterialTheme.typography.bodyMedium)
                    if (school.short.isNotBlank()) {
                        Text(
                            school.short,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceSelectorRow(selectedDevice: String, onSelect: (String) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.pocketuni_accounts_device_label),
            style = MaterialTheme.typography.labelMedium,
        )
        FilterChip(
            selected = selectedDevice == "android",
            onClick = { onSelect("android") },
            label = { Text(stringResource(R.string.pocketuni_accounts_device_android)) },
        )
        FilterChip(
            selected = selectedDevice == "pc",
            onClick = { onSelect("pc") },
            label = { Text(stringResource(R.string.pocketuni_accounts_device_pc)) },
        )
    }
}

@Composable
private fun SavedAccountCard(
    account: PocketUniAccountEntity,
    isCalibrating: Boolean,
    onSelect: () -> Unit,
    onCalibrate: () -> Unit,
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
                        text = "${account.realName} (${account.username})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = listOf(account.schoolName, account.collegeName, account.major)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (account.isSelected) {
                    ToolboxStatusBadge(
                        text = stringResource(R.string.pocketuni_accounts_active_badge),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Text(
                text = stringResource(R.string.pocketuni_accounts_clock_offset, account.clockOffsetMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!account.isSelected) {
                    FilledTonalButton(onClick = onSelect) {
                        Text(stringResource(R.string.pocketuni_accounts_switch))
                    }
                }
                IconButton(onClick = onCalibrate, enabled = !isCalibrating) {
                    Icon(
                        imageVector = Icons.Outlined.AccessTime,
                        contentDescription = stringResource(R.string.pocketuni_nav_calibrate_clock),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteOutline,
                        contentDescription = stringResource(R.string.pocketuni_accounts_remove),
                    )
                }
            }
        }
    }
}

private const val MAX_VISIBLE_SCHOOLS = 6
