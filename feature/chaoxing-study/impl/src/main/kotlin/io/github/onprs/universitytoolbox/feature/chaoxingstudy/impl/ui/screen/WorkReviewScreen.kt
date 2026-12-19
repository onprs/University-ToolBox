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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxTheme
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyWorkCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.WorkDraftDisplayItem
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.WorkReviewUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.WorkReviewViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkReviewScreen(viewModel: WorkReviewViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var editingDraft by remember { mutableStateOf<WorkDraftDisplayItem?>(null) }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    editingDraft?.let { target ->
        EditAnswerDialog(
            initialAnswer = target.entity.rawAnswer,
            onDismiss = { editingDraft = null },
            onSave = { updated ->
                viewModel.updateManualAnswer(target.entity.draftId, updated)
                editingDraft = null
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = state.task?.title ?: stringResource(R.string.chaoxing_study_review_title)) },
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
        bottomBar = {
            WorkReviewBottomBar(
                canSubmit = state.canSubmit,
                isBusy = state.isSubmitting || state.isVerifying,
                onVerify = viewModel::verifyTaskStatus,
                onSubmit = viewModel::submitWork,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        WorkReviewBody(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            onRequery = viewModel::requeryQuestion,
            onEdit = { editingDraft = it },
        )
    }
}

@Composable
private fun WorkReviewBody(
    state: WorkReviewUiState,
    modifier: Modifier,
    onRequery: (String) -> Unit,
    onEdit: (WorkDraftDisplayItem) -> Unit,
) {
    Column(modifier = modifier) {
        if (state.isSubmitting || state.isVerifying || state.busyDraftId != null) {
            ToolboxLinearProgressBar(modifier = Modifier.padding(horizontal = ToolboxSpacing.medium))
        }
        if (state.task?.status == StudyTaskStatus.SUBMISSION_UNKNOWN) {
            Surface(
                color = ToolboxTheme.extendedColors.warningContainer,
                contentColor = ToolboxTheme.extendedColors.onWarningContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(ToolboxSpacing.medium),
            ) {
                Text(
                    text = stringResource(R.string.chaoxing_study_review_unknown_banner),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(ToolboxSpacing.mediumSmall),
                )
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(state.drafts, key = { _, item -> item.entity.draftId }) { index, item ->
                WorkQuestionDraftCard(
                    index = index + 1,
                    item = item,
                    isBusy = state.busyDraftId == item.entity.draftId,
                    onRequery = { onRequery(item.entity.draftId) },
                    onEdit = { onEdit(item) },
                )
            }
        }
    }
}

@Composable
private fun WorkQuestionDraftCard(
    index: Int,
    item: WorkDraftDisplayItem,
    isBusy: Boolean,
    onRequery: () -> Unit,
    onEdit: () -> Unit,
) {
    val draft = item.entity
    val (bg, fg) = when (draft.answerSource) {
        StudyWorkCoordinator.SOURCE_CACHE ->
            ToolboxTheme.extendedColors.successContainer to ToolboxTheme.extendedColors.onSuccessContainer
        StudyWorkCoordinator.SOURCE_ERROR ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }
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
                Text(
                    text = "$index. [${draft.questionType}]",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                ToolboxStatusBadge(
                    text = stringResource(answerSourceLabelRes(draft.answerSource)),
                    containerColor = bg,
                    contentColor = fg,
                )
            }
            Text(text = draft.questionTitle, style = MaterialTheme.typography.bodyMedium)
            if (draft.rawAnswer.isNotBlank()) {
                Text(
                    text = stringResource(R.string.chaoxing_study_review_raw_answer, draft.rawAnswer),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (item.mappedValues.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.chaoxing_study_review_mapped_values,
                        item.mappedValues.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (draft.totalTokens > 0L) {
                Text(
                    text = stringResource(R.string.chaoxing_study_review_tokens, draft.totalTokens),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (draft.errorDetail.isNotBlank()) {
                Text(
                    text = draft.errorDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            WorkQuestionDraftActions(isBusy = isBusy, onEdit = onEdit, onRequery = onRequery)
        }
    }
}

@Composable
private fun WorkQuestionDraftActions(isBusy: Boolean, onEdit: () -> Unit, onRequery: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        TextButton(onClick = onEdit, enabled = !isBusy) {
            Icon(Icons.Outlined.Edit, contentDescription = null)
            Text(
                text = stringResource(R.string.chaoxing_study_review_edit),
                modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
            )
        }
        TextButton(onClick = onRequery, enabled = !isBusy) {
            Icon(Icons.Outlined.Refresh, contentDescription = null)
            Text(
                text = stringResource(R.string.chaoxing_study_review_requery),
                modifier = Modifier.padding(start = ToolboxSpacing.extraSmall),
            )
        }
    }
}

@Composable
private fun WorkReviewBottomBar(canSubmit: Boolean, isBusy: Boolean, onVerify: () -> Unit, onSubmit: () -> Unit) {
    Surface(tonalElevation = ToolboxSpacing.extraSmall) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small, Alignment.End),
        ) {
            OutlinedButton(onClick = onVerify, enabled = !isBusy) {
                Text(text = stringResource(R.string.chaoxing_study_runner_verify_action))
            }
            Button(onClick = onSubmit, enabled = canSubmit && !isBusy) {
                Text(text = stringResource(R.string.chaoxing_study_review_submit))
            }
        }
    }
}

@Composable
private fun EditAnswerDialog(initialAnswer: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var input by remember(initialAnswer) { mutableStateOf(initialAnswer) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.chaoxing_study_review_edit)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text(text = stringResource(R.string.chaoxing_study_review_edit_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onSave(input) }) {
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
