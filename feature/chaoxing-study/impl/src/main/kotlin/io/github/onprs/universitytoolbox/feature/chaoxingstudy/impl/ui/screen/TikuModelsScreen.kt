package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.TikuDiscoveredModel
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuModelDraft
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuRepository
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.TikuModelsUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.TikuModelsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TikuModelsScreen(viewModel: TikuModelsViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var editorModel by remember { mutableStateOf<TikuModelEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    TikuModelsDialogs(
        showEditor = showEditor,
        editorModel = editorModel,
        state = state,
        viewModel = viewModel,
        onCloseEditor = {
            showEditor = false
            editorModel = null
        },
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.chaoxing_study_models_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.chaoxing_study_back),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editorModel = null
                    showEditor = true
                },
            ) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.chaoxing_study_models_add))
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        TikuModelsBody(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            onAdd = {
                editorModel = null
                showEditor = true
            },
            onEdit = { model ->
                editorModel = model
                showEditor = true
            },
            onDelete = viewModel::deleteModel,
            onAssignRole = viewModel::assignSlotRole,
            onToggleDisabled = viewModel::setModelDisabled,
            onTestConn = viewModel::testConnectivity,
            onTestFunc = viewModel::requestFunctionalTest,
        )
    }
}

@Composable
private fun TikuModelsDialogs(
    showEditor: Boolean,
    editorModel: TikuModelEntity?,
    state: TikuModelsUiState,
    viewModel: TikuModelsViewModel,
    onCloseEditor: () -> Unit,
) {
    if (showEditor) {
        ModelEditorDialog(
            existing = editorModel,
            discoveredModels = state.discoveredModels,
            isDiscovering = state.isDiscovering,
            onDiscover = viewModel::discoverModels,
            onCheckReachability = viewModel::checkReachability,
            onDismiss = {
                onCloseEditor()
                viewModel.clearDiscovered()
            },
            onSave = { draft -> viewModel.saveModel(draft, onSaved = onCloseEditor) },
        )
    }
    if (state.pendingFunctionalTestModelId != null) {
        FunctionalTestConfirmDialog(
            onConfirm = viewModel::confirmFunctionalTest,
            onDismiss = viewModel::dismissFunctionalTest,
        )
    }
}

@Composable
private fun TikuModelsBody(
    state: TikuModelsUiState,
    modifier: Modifier,
    onAdd: () -> Unit,
    onEdit: (TikuModelEntity) -> Unit,
    onDelete: (String) -> Unit,
    onAssignRole: (String, String) -> Unit,
    onToggleDisabled: (String, Boolean) -> Unit,
    onTestConn: (String) -> Unit,
    onTestFunc: (String) -> Unit,
) {
    Column(modifier = modifier) {
        if (state.busyModelId != null) {
            ToolboxLinearProgressBar(modifier = Modifier.padding(horizontal = ToolboxSpacing.medium))
        }
        if (state.models.isEmpty()) {
            EmptyStateView(
                title = stringResource(R.string.chaoxing_study_models_empty_title),
                description = stringResource(R.string.chaoxing_study_models_empty_desc),
                icon = Icons.Outlined.Psychology,
                actionLabel = stringResource(R.string.chaoxing_study_models_add),
                onAction = onAdd,
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(ToolboxSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(state.models, key = { it.modelId }) { model ->
                    TikuModelCard(
                        model = model,
                        isBusy = state.busyModelId == model.modelId,
                        onEdit = { onEdit(model) },
                        onDelete = { onDelete(model.modelId) },
                        onAssignRole = { role -> onAssignRole(model.modelId, role) },
                        onToggleDisabled = { disabled -> onToggleDisabled(model.modelId, disabled) },
                        onTestConn = { onTestConn(model.modelId) },
                        onTestFunc = { onTestFunc(model.modelId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TikuModelCard(
    model: TikuModelEntity,
    isBusy: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAssignRole: (String) -> Unit,
    onToggleDisabled: (Boolean) -> Unit,
    onTestConn: () -> Unit,
    onTestFunc: () -> Unit,
) {
    val roles = listOf(
        TikuSlotRole.DEFAULT,
        TikuSlotRole.CAPTION,
        TikuSlotRole.TRANSCRIBE,
        TikuSlotRole.NONE,
    )
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = model.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${model.protocol} · ${model.upstreamModel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = !model.disabled, onCheckedChange = { enabled -> onToggleDisabled(!enabled) })
            }
            Text(
                text = "${model.baseUrl}${if (model.maskedApiKey.isNotBlank()) " · ${model.maskedApiKey}" else ""}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                items(roles) { role ->
                    FilterChip(
                        selected = model.slotRole == role,
                        onClick = { onAssignRole(role) },
                        label = { Text(text = stringResource(slotRoleLabelRes(role))) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                if (model.vision) {
                    ToolboxStatusBadge(
                        text = stringResource(R.string.chaoxing_study_models_cap_vision),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                if (model.audio) {
                    ToolboxStatusBadge(
                        text = stringResource(R.string.chaoxing_study_models_cap_audio),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            TikuModelCardActions(
                isBusy = isBusy,
                onTestConn = onTestConn,
                onTestFunc = onTestFunc,
                onEdit = onEdit,
                onDelete = onDelete,
            )
        }
    }
}

@Composable
private fun TikuModelCardActions(
    isBusy: Boolean,
    onTestConn: () -> Unit,
    onTestFunc: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
            TextButton(onClick = onTestConn, enabled = !isBusy) {
                Text(text = stringResource(R.string.chaoxing_study_models_check_conn))
            }
            TextButton(onClick = onTestFunc, enabled = !isBusy) {
                Text(text = stringResource(R.string.chaoxing_study_models_test_func))
            }
        }
        Row {
            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = stringResource(R.string.chaoxing_study_models_edit),
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = stringResource(R.string.chaoxing_study_delete),
                )
            }
        }
    }
}

@Composable
private fun ModelEditorDialog(
    existing: TikuModelEntity?,
    discoveredModels: List<TikuDiscoveredModel>,
    isDiscovering: Boolean,
    onDiscover: (String, String, String, String, Boolean, Boolean, String?) -> Unit,
    onCheckReachability: (String, String, String, Boolean, Boolean, String?) -> Unit,
    onDismiss: () -> Unit,
    onSave: (TikuModelDraft) -> Unit,
) {
    var form by remember(existing) {
        mutableStateOf(
            ModelEditorFormState(
                displayName = existing?.displayName.orEmpty(),
                protocol = existing?.protocol ?: TikuRepository.PROTOCOL_OPENAI,
                baseUrl = existing?.baseUrl.orEmpty(),
                upstreamModel = existing?.upstreamModel.orEmpty(),
                vendor = existing?.vendor.orEmpty(),
                vision = existing?.vision ?: false,
                audio = existing?.audio ?: false,
                toolCall = existing?.toolCall ?: false,
                reasoning = existing?.reasoning ?: false,
                contextLength = existing?.contextLength ?: 0,
                maxOutputTokensText = (existing?.maxOutputTokens ?: TikuModelDraft.DEFAULT_MAX_OUTPUT_TOKENS)
                    .toString(),
                allowLoopback = existing?.allowLoopback ?: false,
                allowPrivateLan = existing?.allowPrivateLan ?: false,
                disabled = existing?.disabled ?: false,
            ),
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (existing == null) R.string.chaoxing_study_models_add else R.string.chaoxing_study_models_edit,
                ),
            )
        },
        text = {
            ModelEditorFormContent(
                form = form,
                isEditing = existing != null,
                discoveredModels = discoveredModels,
                isDiscovering = isDiscovering,
                onFormChange = { form = it },
                onDiscover = {
                    onDiscover(
                        form.protocol,
                        form.baseUrl,
                        form.apiKey,
                        form.vendor,
                        form.allowLoopback,
                        form.allowPrivateLan,
                        existing?.modelId,
                    )
                },
                onCheckReachability = {
                    onCheckReachability(
                        form.protocol,
                        form.baseUrl,
                        form.apiKey,
                        form.allowLoopback,
                        form.allowPrivateLan,
                        existing?.modelId,
                    )
                },
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(form.toDraft(existing))
                },
            ) {
                Text(text = stringResource(R.string.chaoxing_study_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.chaoxing_study_cancel))
            }
        },
    )
}

private data class ModelEditorFormState(
    val displayName: String = "",
    val protocol: String = TikuRepository.PROTOCOL_OPENAI,
    val baseUrl: String = "",
    val upstreamModel: String = "",
    val apiKey: String = "",
    val vendor: String = "",
    val vision: Boolean = false,
    val audio: Boolean = false,
    val toolCall: Boolean = false,
    val reasoning: Boolean = false,
    val contextLength: Int = 0,
    val maxOutputTokensText: String = TikuModelDraft.DEFAULT_MAX_OUTPUT_TOKENS.toString(),
    val allowLoopback: Boolean = false,
    val allowPrivateLan: Boolean = false,
    val disabled: Boolean = false,
) {
    fun toDraft(existing: TikuModelEntity?): TikuModelDraft = TikuModelDraft(
        modelId = existing?.modelId.orEmpty(),
        displayName = displayName,
        protocol = protocol,
        vendor = vendor,
        baseUrl = baseUrl,
        upstreamModel = upstreamModel,
        plainApiKey = apiKey.takeIf { it.isNotBlank() },
        vision = vision,
        audio = audio,
        toolCall = toolCall,
        reasoning = reasoning,
        contextLength = contextLength,
        maxOutputTokens = maxOutputTokensText.trim().toIntOrNull()
            ?: existing?.maxOutputTokens
            ?: TikuModelDraft.DEFAULT_MAX_OUTPUT_TOKENS,
        allowLoopback = allowLoopback,
        allowPrivateLan = allowPrivateLan,
        disabled = disabled,
        slotRole = existing?.slotRole ?: TikuSlotRole.NONE,
    )
}

@Composable
private fun ModelEditorFormContent(
    form: ModelEditorFormState,
    isEditing: Boolean,
    discoveredModels: List<TikuDiscoveredModel>,
    isDiscovering: Boolean,
    onFormChange: (ModelEditorFormState) -> Unit,
    onDiscover: () -> Unit,
    onCheckReachability: () -> Unit,
) {
    val protocols = listOf(
        TikuRepository.PROTOCOL_OPENAI,
        TikuRepository.PROTOCOL_ANTHROPIC,
        TikuRepository.PROTOCOL_GEMINI,
        TikuRepository.PROTOCOL_OLLAMA,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        Text(
            text = stringResource(R.string.chaoxing_study_models_protocol),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
            items(protocols) { item ->
                FilterChip(
                    selected = form.protocol == item,
                    onClick = { onFormChange(form.copy(protocol = item)) },
                    label = { Text(text = item) },
                )
            }
        }
        ModelEditorTextFields(
            form = form,
            isEditing = isEditing,
            onFormChange = onFormChange,
        )
        ModelProbeAndDiscoverySection(
            form = form,
            discoveredModels = discoveredModels,
            isDiscovering = isDiscovering,
            onFormChange = onFormChange,
            onDiscover = onDiscover,
            onCheckReachability = onCheckReachability,
        )
        ModelFlagRow(stringResource(R.string.chaoxing_study_models_cap_vision), form.vision) {
            onFormChange(form.copy(vision = it))
        }
        ModelFlagRow(stringResource(R.string.chaoxing_study_models_cap_audio), form.audio) {
            onFormChange(form.copy(audio = it))
        }
        ModelFlagRow(stringResource(R.string.chaoxing_study_models_cap_reasoning), form.reasoning) {
            onFormChange(form.copy(reasoning = it))
        }
        ModelFlagRow(stringResource(R.string.chaoxing_study_models_allow_loopback), form.allowLoopback) {
            onFormChange(form.copy(allowLoopback = it))
        }
        ModelFlagRow(stringResource(R.string.chaoxing_study_models_allow_lan), form.allowPrivateLan) {
            onFormChange(form.copy(allowPrivateLan = it))
        }
    }
}

@Composable
private fun ModelEditorTextFields(
    form: ModelEditorFormState,
    isEditing: Boolean,
    onFormChange: (ModelEditorFormState) -> Unit,
) {
    OutlinedTextField(
        value = form.displayName,
        onValueChange = { onFormChange(form.copy(displayName = it)) },
        label = { Text(text = stringResource(R.string.chaoxing_study_models_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.baseUrl,
        onValueChange = { onFormChange(form.copy(baseUrl = it)) },
        label = { Text(text = stringResource(R.string.chaoxing_study_models_base_url)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.apiKey,
        onValueChange = { onFormChange(form.copy(apiKey = it)) },
        label = {
            val labelRes = if (isEditing) {
                R.string.chaoxing_study_models_api_key_keep
            } else {
                R.string.chaoxing_study_models_api_key
            }
            Text(text = stringResource(labelRes))
        },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.vendor,
        onValueChange = { onFormChange(form.copy(vendor = it)) },
        label = { Text(text = stringResource(R.string.chaoxing_study_models_vendor)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.upstreamModel,
        onValueChange = { onFormChange(form.copy(upstreamModel = it)) },
        label = { Text(text = stringResource(R.string.chaoxing_study_models_model_id)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = form.maxOutputTokensText,
        onValueChange = { input ->
            onFormChange(form.copy(maxOutputTokensText = input.filter(Char::isDigit)))
        },
        label = { Text(text = stringResource(R.string.chaoxing_study_models_max_tokens)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun ModelProbeAndDiscoverySection(
    form: ModelEditorFormState,
    discoveredModels: List<TikuDiscoveredModel>,
    isDiscovering: Boolean,
    onFormChange: (ModelEditorFormState) -> Unit,
    onDiscover: () -> Unit,
    onCheckReachability: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        OutlinedButton(
            onClick = onDiscover,
            enabled = !isDiscovering && form.baseUrl.isNotBlank(),
            modifier = Modifier.weight(1f),
        ) {
            Text(text = stringResource(R.string.chaoxing_study_models_discover))
        }
        OutlinedButton(
            onClick = onCheckReachability,
            enabled = !isDiscovering && form.baseUrl.isNotBlank(),
            modifier = Modifier.weight(1f),
        ) {
            Text(text = stringResource(R.string.chaoxing_study_models_check_conn))
        }
    }
    if (discoveredModels.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall)) {
            items(discoveredModels.take(MAX_DISCOVERED_CHIPS)) { item ->
                FilterChip(
                    selected = form.upstreamModel == item.id,
                    onClick = {
                        onFormChange(
                            form.copy(
                                upstreamModel = item.id,
                                displayName = form.displayName.ifBlank { item.displayName.ifBlank { item.id } },
                                vision = "vision" in item.capabilities,
                                audio = "audio" in item.capabilities,
                                toolCall = "tool_call" in item.capabilities || "tools" in item.capabilities,
                                reasoning = "reasoning" in item.capabilities,
                                contextLength = item.context.takeIf { it > 0 } ?: form.contextLength,
                            ),
                        )
                    },
                    label = { Text(text = item.id) },
                )
            }
        }
    }
}

@Composable
private fun ModelFlagRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(text = label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FunctionalTestConfirmDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.chaoxing_study_models_func_confirm_title)) },
        text = { Text(text = stringResource(R.string.chaoxing_study_models_func_confirm_desc)) },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(text = stringResource(R.string.chaoxing_study_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.chaoxing_study_cancel))
            }
        },
    )
}

private const val MAX_DISCOVERED_CHIPS = 24
