package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxTheme
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyPlanStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyTaskStatus
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyPlanCoordinator
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.StudyWorkCoordinator

@StringRes
internal fun planStatusLabelRes(status: String): Int = when (status) {
    StudyPlanStatus.RUNNING -> R.string.chaoxing_study_status_running
    StudyPlanStatus.PAUSED -> R.string.chaoxing_study_status_paused
    StudyPlanStatus.COMPLETED -> R.string.chaoxing_study_status_completed
    StudyPlanStatus.STOPPED -> R.string.chaoxing_study_status_stopped
    StudyPlanStatus.ATTENTION_REQUIRED -> R.string.chaoxing_study_status_attention
    else -> R.string.chaoxing_study_status_paused
}

@StringRes
internal fun taskStatusLabelRes(status: String): Int = when (status) {
    StudyTaskStatus.PENDING -> R.string.chaoxing_study_status_pending
    StudyTaskStatus.RUNNING -> R.string.chaoxing_study_status_running
    StudyTaskStatus.PAUSED -> R.string.chaoxing_study_status_paused
    StudyTaskStatus.WAITING_REVIEW -> R.string.chaoxing_study_status_waiting_review
    StudyTaskStatus.VERIFYING -> R.string.chaoxing_study_status_verifying
    StudyTaskStatus.COMPLETED -> R.string.chaoxing_study_status_completed
    StudyTaskStatus.NEEDS_VERIFICATION -> R.string.chaoxing_study_status_needs_verification
    StudyTaskStatus.AUTH_EXPIRED -> R.string.chaoxing_study_status_auth_expired
    StudyTaskStatus.SUBMISSION_UNKNOWN -> R.string.chaoxing_study_status_submission_unknown
    StudyTaskStatus.FAILED -> R.string.chaoxing_study_status_failed
    StudyTaskStatus.SKIPPED -> R.string.chaoxing_study_status_skipped
    else -> R.string.chaoxing_study_status_pending
}

@StringRes
internal fun kindLabelRes(kind: String): Int = when (kind) {
    StudyPlanCoordinator.KIND_VIDEO -> R.string.chaoxing_study_kind_video
    StudyPlanCoordinator.KIND_AUDIO -> R.string.chaoxing_study_kind_audio
    StudyPlanCoordinator.KIND_DOCUMENT -> R.string.chaoxing_study_kind_document
    StudyPlanCoordinator.KIND_QUIZ -> R.string.chaoxing_study_kind_quiz
    else -> R.string.chaoxing_study_kind_other
}

@StringRes
internal fun slotRoleLabelRes(role: String): Int = when (role) {
    TikuSlotRole.DEFAULT -> R.string.chaoxing_study_slot_default
    TikuSlotRole.CAPTION -> R.string.chaoxing_study_slot_caption
    TikuSlotRole.TRANSCRIBE -> R.string.chaoxing_study_slot_transcribe
    else -> R.string.chaoxing_study_slot_none
}

@StringRes
internal fun answerSourceLabelRes(source: String): Int = when (source) {
    StudyWorkCoordinator.SOURCE_CACHE -> R.string.chaoxing_study_source_cache
    StudyWorkCoordinator.SOURCE_LLM -> R.string.chaoxing_study_source_llm
    StudyWorkCoordinator.SOURCE_MANUAL -> R.string.chaoxing_study_source_manual
    else -> R.string.chaoxing_study_source_error
}

@Composable
internal fun statusBadgeColors(status: String): Pair<Color, Color> = when (status) {
    StudyPlanStatus.COMPLETED,
    StudyTaskStatus.COMPLETED,
    -> ToolboxTheme.extendedColors.successContainer to ToolboxTheme.extendedColors.onSuccessContainer

    StudyPlanStatus.RUNNING,
    StudyTaskStatus.RUNNING,
    StudyTaskStatus.VERIFYING,
    -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer

    StudyPlanStatus.ATTENTION_REQUIRED,
    StudyTaskStatus.WAITING_REVIEW,
    StudyTaskStatus.NEEDS_VERIFICATION,
    StudyTaskStatus.SUBMISSION_UNKNOWN,
    -> ToolboxTheme.extendedColors.warningContainer to ToolboxTheme.extendedColors.onWarningContainer

    StudyTaskStatus.FAILED,
    StudyTaskStatus.AUTH_EXPIRED,
    -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

    else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
}
