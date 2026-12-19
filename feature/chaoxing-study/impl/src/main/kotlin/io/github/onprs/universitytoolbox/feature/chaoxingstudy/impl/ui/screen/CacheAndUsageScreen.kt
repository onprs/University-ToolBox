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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxLinearProgressBar
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.R
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.TikuUsageSummary
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CacheAndUsageUiState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CacheAndUsageViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheAndUsageScreen(viewModel: CacheAndUsageViewModel, onBack: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.chaoxing_study_cache_title)) },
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        CacheAndUsageBody(
            state = state,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            onDownloadFont = viewModel::downloadSecretFont,
            onReleaseFont = viewModel::releaseSecretFontMemory,
            onDeleteFont = viewModel::deleteSecretFontAsset,
            onSaveSettings = viewModel::saveRuntimeSettings,
            onResetSettings = viewModel::resetRuntimeSettings,
            onPurgeExpired = viewModel::purgeExpiredCache,
            onFilterChange = viewModel::updateCacheFilter,
            onInvalidateEntry = viewModel::invalidateCacheEntry,
        )
    }
}

@Composable
private fun CacheAndUsageBody(
    state: CacheAndUsageUiState,
    modifier: Modifier,
    onDownloadFont: () -> Unit,
    onReleaseFont: () -> Unit,
    onDeleteFont: () -> Unit,
    onSaveSettings: (StudyRuntimeSettings) -> Unit,
    onResetSettings: () -> Unit,
    onPurgeExpired: () -> Unit,
    onFilterChange: (String) -> Unit,
    onInvalidateEntry: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.mediumSmall),
        modifier = modifier,
    ) {
        item(key = "usage") { UsageSummaryCard(summary = state.usageSummary) }
        item(key = "font") {
            SecretFontCard(state.secretFontState, onDownloadFont, onReleaseFont, onDeleteFont)
        }
        item(key = "settings") {
            RuntimeSettingsCard(
                settings = state.settings,
                onSave = onSaveSettings,
                onReset = onResetSettings,
            )
        }
        item(key = "cache_header") {
            ToolboxSectionHeader(
                title = stringResource(R.string.chaoxing_study_cache_entries_title),
                trailingContent = {
                    TextButton(onClick = onPurgeExpired) {
                        Text(text = stringResource(R.string.chaoxing_study_cache_purge))
                    }
                },
            )
        }
        item(key = "cache_search") {
            OutlinedTextField(
                value = state.cacheFilter,
                onValueChange = onFilterChange,
                singleLine = true,
                placeholder = { Text(text = stringResource(R.string.chaoxing_study_cache_search)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (state.filteredCacheEntries.isEmpty()) {
            item(key = "cache_empty") {
                Text(
                    text = stringResource(R.string.chaoxing_study_cache_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(state.filteredCacheEntries, key = { it.id }) { entry ->
                CacheEntryCard(entry = entry, onInvalidate = { onInvalidateEntry(entry.id) })
            }
        }
    }
}

@Composable
private fun UsageSummaryCard(summary: TikuUsageSummary) {
    val hitPercent = (summary.cacheHitRate * 100f).roundToInt()
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Text(
                text = stringResource(R.string.chaoxing_study_usage_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.chaoxing_study_usage_queries, summary.totalQueries),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.chaoxing_study_usage_hit_rate, hitPercent, summary.cacheHits),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(
                    R.string.chaoxing_study_usage_tokens,
                    summary.totalTokens,
                    summary.totalInputTokens,
                    summary.totalOutputTokens,
                ),
                style = MaterialTheme.typography.bodySmall,
            )
            if (summary.incompleteCount > 0) {
                Text(
                    text = stringResource(R.string.chaoxing_study_usage_incomplete, summary.incompleteCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun SecretFontCard(
    fontState: SecretFontAssetState,
    onDownload: () -> Unit,
    onRelease: () -> Unit,
    onDelete: () -> Unit,
) {
    val statusText = when {
        !fontState.isStatusReady -> stringResource(R.string.chaoxing_study_font_status_checking)
        fontState.isLoadedInMemory -> stringResource(R.string.chaoxing_study_font_status_loaded)
        fontState.isDownloaded -> stringResource(R.string.chaoxing_study_font_status_ready)
        else -> stringResource(R.string.chaoxing_study_font_status_missing)
    }
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Text(
                text = stringResource(R.string.chaoxing_study_font_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.chaoxing_study_font_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(text = statusText, style = MaterialTheme.typography.labelMedium)
            if (fontState.isDownloading) {
                ToolboxLinearProgressBar(progress = fontState.downloadProgress)
            }
            fontState.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (fontState.isStatusReady) {
                Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                    if (!fontState.isDownloaded && !fontState.isLoadedInMemory) {
                        Button(onClick = onDownload, enabled = !fontState.isDownloading) {
                            Text(text = stringResource(R.string.chaoxing_study_font_download))
                        }
                    }
                    if (fontState.isLoadedInMemory) {
                        OutlinedButton(onClick = onRelease) {
                            Text(text = stringResource(R.string.chaoxing_study_font_release))
                        }
                    }
                    if (fontState.isDownloaded) {
                        TextButton(onClick = onDelete, enabled = !fontState.isDownloading) {
                            Text(text = stringResource(R.string.chaoxing_study_font_delete))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RuntimeSettingsCard(
    settings: StudyRuntimeSettings,
    onSave: (StudyRuntimeSettings) -> Unit,
    onReset: () -> Unit,
) {
    var globalVal by remember(settings.globalConcurrency) { mutableFloatStateOf(settings.globalConcurrency.toFloat()) }
    var accountVal by remember(settings.perAccountConcurrency) {
        mutableFloatStateOf(settings.perAccountConcurrency.toFloat())
    }
    var tikuVal by remember(settings.tikuConcurrency) { mutableFloatStateOf(settings.tikuConcurrency.toFloat()) }
    var intervalVal by remember(settings.requestIntervalMs) {
        mutableFloatStateOf(settings.requestIntervalMs.toFloat())
    }
    var defaultMode by remember(settings.defaultWorkSubmitMode) { mutableStateOf(settings.defaultWorkSubmitMode) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Text(
                text = stringResource(R.string.chaoxing_study_settings_title),
                style = MaterialTheme.typography.titleMedium,
            )
            RuntimeSettingSlider(
                label = "${stringResource(R.string.chaoxing_study_settings_global_conc)}: ${globalVal.roundToInt()}",
                value = globalVal,
                range = 1f..StudyRuntimeSettings.MAX_GLOBAL_CONCURRENCY.toFloat(),
                onChange = { globalVal = it },
            )
            RuntimeSettingSlider(
                label = "${stringResource(R.string.chaoxing_study_settings_account_conc)}: ${accountVal.roundToInt()}",
                value = accountVal,
                range = 1f..StudyRuntimeSettings.MAX_PER_ACCOUNT_CONCURRENCY.toFloat(),
                onChange = { accountVal = it },
            )
            RuntimeSettingSlider(
                label = "${stringResource(R.string.chaoxing_study_settings_tiku_conc)}: ${tikuVal.roundToInt()}",
                value = tikuVal,
                range = 1f..StudyRuntimeSettings.MAX_TIKU_CONCURRENCY.toFloat(),
                onChange = { tikuVal = it },
            )
            val minInterval = StudyRuntimeSettings.MIN_INTERVAL_MS.toFloat()
            val maxInterval = StudyRuntimeSettings.MAX_INTERVAL_MS.toFloat()
            RuntimeSettingSlider(
                label = "${stringResource(R.string.chaoxing_study_settings_interval)}: ${intervalVal.roundToInt()} ms",
                value = intervalVal,
                range = minInterval..maxInterval,
                onChange = { intervalVal = it },
            )
            WorkSubmitModeRow(
                selectedMode = defaultMode,
                onSelect = { defaultMode = it },
            )
            RuntimeSettingsActionsRow(
                modifier = Modifier.align(Alignment.End),
                onReset = {
                    val defaults = StudyRuntimeSettings()
                    globalVal = defaults.globalConcurrency.toFloat()
                    accountVal = defaults.perAccountConcurrency.toFloat()
                    tikuVal = defaults.tikuConcurrency.toFloat()
                    intervalVal = defaults.requestIntervalMs.toFloat()
                    defaultMode = defaults.defaultWorkSubmitMode
                    onReset()
                },
                onSave = {
                    onSave(
                        settings.copy(
                            globalConcurrency = globalVal.roundToInt(),
                            perAccountConcurrency = accountVal.roundToInt(),
                            tikuConcurrency = tikuVal.roundToInt(),
                            requestIntervalMs = intervalVal.roundToInt().toLong(),
                            defaultWorkSubmitMode = defaultMode,
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun RuntimeSettingsActionsRow(modifier: Modifier, onReset: () -> Unit, onSave: () -> Unit) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        TextButton(onClick = onReset) {
            Text(text = stringResource(R.string.chaoxing_study_reset_defaults))
        }
        Button(onClick = onSave) {
            Text(text = stringResource(R.string.chaoxing_study_save))
        }
    }
}

@Composable
private fun WorkSubmitModeRow(selectedMode: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        FilterChip(
            selected = selectedMode == WorkSubmitMode.REVIEW,
            onClick = { onSelect(WorkSubmitMode.REVIEW) },
            label = { Text(text = stringResource(R.string.chaoxing_study_mode_review)) },
        )
        FilterChip(
            selected = selectedMode == WorkSubmitMode.AUTO,
            onClick = { onSelect(WorkSubmitMode.AUTO) },
            label = { Text(text = stringResource(R.string.chaoxing_study_mode_auto)) },
        )
    }
}

@Composable
private fun RuntimeSettingSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Text(text = label, style = MaterialTheme.typography.bodySmall)
    Slider(value = value, onValueChange = onChange, valueRange = range)
}

@Composable
private fun CacheEntryCard(entry: TikuCacheEntryEntity, onInvalidate: () -> Unit) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(ToolboxSpacing.mediumSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.questionTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.answer,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onInvalidate) {
                Text(text = stringResource(R.string.chaoxing_study_cache_invalidate))
            }
        }
    }
}
