package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniCategoryDot
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.CATEGORY_FILTER_KEY
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabConfigUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabConfigViewModel
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniGrabMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PocketUniGrabConfigScreen(viewModel: PocketUniGrabConfigViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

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
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.pocketuni_grab_config_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.pocketuni_nav_back),
                        )
                    }
                },
            )
        },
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
            item(key = "target") {
                GrabTargetSection(state = state, viewModel = viewModel)
            }
            item(key = "timing") {
                GrabTimingSection(state = state, viewModel = viewModel)
            }
            if (state.materialFields.isNotEmpty()) {
                item(key = "materials") {
                    GrabMaterialsSection(state = state, viewModel = viewModel)
                }
            }
            item(key = "submit") {
                Button(
                    onClick = { viewModel.submit(onStarted = onBack) },
                    enabled = !state.isSubmitting && !state.isLoadingMaterials,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.pocketuni_grab_start_button))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrabTargetSection(state: PocketUniGrabConfigUiState, viewModel: PocketUniGrabConfigViewModel) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                FilterChip(
                    selected = state.mode == PocketUniGrabMode.BY_IDS,
                    onClick = { viewModel.selectMode(PocketUniGrabMode.BY_IDS) },
                    enabled = !state.isSubmitting,
                    label = { Text(stringResource(R.string.pocketuni_grab_mode_ids)) },
                )
                FilterChip(
                    selected = state.mode == PocketUniGrabMode.BY_FILTER,
                    onClick = { viewModel.selectMode(PocketUniGrabMode.BY_FILTER) },
                    enabled = !state.isSubmitting,
                    label = { Text(stringResource(R.string.pocketuni_grab_mode_filter)) },
                )
            }
            OutlinedTextField(
                value = state.taskName,
                onValueChange = { v -> viewModel.updateState { it.copy(taskName = v) } },
                label = { Text(stringResource(R.string.pocketuni_grab_task_name_label)) },
                enabled = !state.isSubmitting,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.mode == PocketUniGrabMode.BY_IDS) {
                OutlinedTextField(
                    value = state.activityIdsInput,
                    onValueChange = viewModel::updateActivityIdsInput,
                    label = { Text(stringResource(R.string.pocketuni_grab_ids_label)) },
                    enabled = !state.isSubmitting,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                GrabFilterTargetFields(state = state, viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GrabFilterTargetFields(state: PocketUniGrabConfigUiState, viewModel: PocketUniGrabConfigViewModel) {
    if (state.categoryOptions.isNotEmpty()) {
        val categoryOrder = state.categoryOptions.map { it.name.trim() }
        Text(
            text = stringResource(R.string.pocketuni_grab_categories_label),
            style = MaterialTheme.typography.labelLarge,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            state.categoryOptions.forEach { option ->
                val optId = option.effectiveIdForGroup(CATEGORY_FILTER_KEY)
                val isSelected = optId in state.selectedCategoryIds
                FilterChip(
                    selected = isSelected,
                    onClick = { viewModel.toggleCategory(optId) },
                    enabled = !state.isSubmitting,
                    leadingIcon = {
                        PocketUniCategoryDot(categoryName = option.name, categoryOrder = categoryOrder)
                    },
                    label = { Text(option.name) },
                )
            }
        }
    }
    OutlinedTextField(
        value = state.includeKeywordsInput,
        onValueChange = { v -> viewModel.updateState { it.copy(includeKeywordsInput = v) } },
        label = { Text(stringResource(R.string.pocketuni_grab_include_label)) },
        enabled = !state.isSubmitting,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = state.excludeKeywordsInput,
        onValueChange = { v -> viewModel.updateState { it.copy(excludeKeywordsInput = v) } },
        label = { Text(stringResource(R.string.pocketuni_grab_exclude_label)) },
        enabled = !state.isSubmitting,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun GrabTimingSection(state: PocketUniGrabConfigUiState, viewModel: PocketUniGrabConfigViewModel) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                NumericConfigField(
                    value = state.pollIntervalMsInput,
                    onValueChange = { v -> viewModel.updateState { it.copy(pollIntervalMsInput = v) } },
                    label = stringResource(R.string.pocketuni_grab_poll_interval_label),
                    modifier = Modifier.weight(1f),
                )
                NumericConfigField(
                    value = state.retryIntervalMsInput,
                    onValueChange = { v -> viewModel.updateState { it.copy(retryIntervalMsInput = v) } },
                    label = stringResource(R.string.pocketuni_grab_retry_interval_label),
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                NumericConfigField(
                    value = state.retryWindowMsInput,
                    onValueChange = { v -> viewModel.updateState { it.copy(retryWindowMsInput = v) } },
                    label = stringResource(R.string.pocketuni_grab_retry_window_label),
                    modifier = Modifier.weight(1f),
                )
                NumericConfigField(
                    value = state.preStartMsInput,
                    onValueChange = { v -> viewModel.updateState { it.copy(preStartMsInput = v) } },
                    label = stringResource(R.string.pocketuni_grab_pre_start_label),
                    modifier = Modifier.weight(1f),
                )
            }
            NumericConfigField(
                value = state.maxAttemptsInput,
                onValueChange = { v -> viewModel.updateState { it.copy(maxAttemptsInput = v) } },
                label = stringResource(R.string.pocketuni_grab_max_attempts_label),
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchConfigRow(
                label = stringResource(R.string.pocketuni_grab_dry_run),
                checked = state.dryRun,
                onCheckedChange = { c -> viewModel.updateState { it.copy(dryRun = c) } },
            )
            SwitchConfigRow(
                label = stringResource(R.string.pocketuni_grab_once),
                checked = state.once,
                onCheckedChange = { c -> viewModel.updateState { it.copy(once = c) } },
            )
        }
    }
}

@Composable
private fun GrabMaterialsSection(state: PocketUniGrabConfigUiState, viewModel: PocketUniGrabConfigViewModel) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            ToolboxSectionHeader(title = stringResource(R.string.pocketuni_grab_materials_section))
            val requiredTag = stringResource(R.string.pocketuni_detail_material_required)
            state.materialFields.forEach { field ->
                val label = if (field.isRequired) "${field.title} ($requiredTag)" else field.title
                OutlinedTextField(
                    value = state.materialInputs[field.id].orEmpty(),
                    onValueChange = { viewModel.updateMaterialInput(field.id, it) },
                    label = { Text(label) },
                    placeholder = {
                        Text(
                            if (field.isAttachmentType) {
                                stringResource(R.string.pocketuni_detail_material_attachment_hint)
                            } else {
                                field.desc
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun NumericConfigField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { next -> onValueChange(next.filter { it.isDigit() }) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

@Composable
private fun SwitchConfigRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
