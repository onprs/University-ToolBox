package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniActivityCard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString

@Composable
internal fun PocketUniActivitiesTab(
    state: PocketUniHomeUiState,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onUpdateFilters: (status: Int, sort: Int, selectedFilters: Map<String, Long>) -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
) {
    var showFilterDialog by remember { mutableStateOf(false) }
    val supportedGroups = state.supportedFilterGroups

    Column(modifier = Modifier.fillMaxSize()) {
        ActivitySearchAndFilterBar(
            state = state,
            hasMoreFilters = supportedGroups.isNotEmpty(),
            onSearchChange = onSearchChange,
            onSearchSubmit = onSearchSubmit,
            onSelectStatus = { status ->
                onUpdateFilters(status, state.sortOption, state.selectedFilters)
            },
            onSelectSort = { sort ->
                onUpdateFilters(state.statusFilter, sort, state.selectedFilters)
            },
            onOpenMoreFilters = { showFilterDialog = true },
        )

        ActivitiesResultContent(
            state = state,
            onSearchSubmit = onSearchSubmit,
            onLoadMore = onLoadMore,
            onOpenActivity = onOpenActivity,
            modifier = Modifier.weight(1f),
        )
    }

    if (showFilterDialog && supportedGroups.isNotEmpty()) {
        ActivityDynamicFilterDialog(
            groups = supportedGroups,
            selectedFilters = state.selectedFilters,
            onApply = { filters ->
                showFilterDialog = false
                onUpdateFilters(state.statusFilter, state.sortOption, filters)
            },
            onDismiss = { showFilterDialog = false },
        )
    }
}

@Composable
private fun ActivitiesResultContent(
    state: PocketUniHomeUiState,
    onSearchSubmit: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        state.isLoadingActivities && state.activities.isEmpty() -> LoadingStateView(modifier = modifier)
        state.activitiesError != null && state.activities.isEmpty() -> ErrorStateView(
            title = stringResource(R.string.pocketuni_empty_activities),
            message = state.activitiesError.asString(),
            onRetry = onSearchSubmit,
            modifier = modifier,
        )
        state.activities.isEmpty() -> EmptyStateView(
            title = stringResource(R.string.pocketuni_empty_activities),
            description = stringResource(R.string.pocketuni_empty_activities_desc),
            actionLabel = stringResource(R.string.pocketuni_nav_refresh),
            onAction = onSearchSubmit,
            modifier = modifier,
        )
        else -> LazyColumn(
            modifier = modifier,
            contentPadding = PaddingValues(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            itemsIndexed(state.activities, key = { idx, item -> "act_${idx}_${item.id}" }) { _, item ->
                PocketUniActivityCard(
                    item = item,
                    onClick = { onOpenActivity(item.id, item.name) },
                )
            }
            state.activitiesError?.let { errorText ->
                item(key = "activities_page_error") {
                    PaginationErrorRow(
                        message = errorText.asString(),
                        onRetry = if (state.isActivitiesPaginationError) onLoadMore else onSearchSubmit,
                    )
                }
            }
            if (state.hasMoreActivities) {
                item(key = "load_more") {
                    FilledTonalButton(
                        onClick = onLoadMore,
                        enabled = !state.isLoadingActivities,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.pocketuni_load_more))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PaginationErrorRow(message: String, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = ToolboxSpacing.extraSmall),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.pocketuni_common_retry))
        }
    }
}

@Composable
private fun ActivitySearchAndFilterBar(
    state: PocketUniHomeUiState,
    hasMoreFilters: Boolean,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectStatus: (Int) -> Unit,
    onSelectSort: (Int) -> Unit,
    onOpenMoreFilters: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.extraSmall),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.searchKeyword,
                onValueChange = onSearchChange,
                placeholder = { Text(stringResource(R.string.pocketuni_search_activity_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
                trailingIcon = {
                    IconButton(onClick = onSearchSubmit) {
                        Icon(Icons.Outlined.Search, contentDescription = null)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            if (hasMoreFilters) {
                IconButton(onClick = onOpenMoreFilters) {
                    Icon(
                        imageVector = Icons.Outlined.FilterList,
                        contentDescription = stringResource(R.string.pocketuni_filter_more),
                    )
                }
            }
        }

        val statusOptions = listOf(
            0 to R.string.pocketuni_filter_all,
            1 to R.string.pocketuni_filter_upcoming,
            2 to R.string.pocketuni_filter_ongoing,
            3 to R.string.pocketuni_filter_ended,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
            items(statusOptions, key = { it.first }) { (code, labelRes) ->
                FilterChip(
                    selected = state.statusFilter == code,
                    onClick = { onSelectStatus(code) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }

        val sortOptions = listOf(
            0 to R.string.pocketuni_sort_default,
            1 to R.string.pocketuni_sort_starting_soon,
            2 to R.string.pocketuni_sort_popular,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
            items(sortOptions, key = { it.first }) { (code, labelRes) ->
                FilterChip(
                    selected = state.sortOption == code,
                    onClick = { onSelectSort(code) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
    }
}

@Composable
private fun ActivityDynamicFilterDialog(
    groups: List<PuActivityFilterGroupDto>,
    selectedFilters: Map<String, Long>,
    onApply: (Map<String, Long>) -> Unit,
    onDismiss: () -> Unit,
) {
    val draft = remember(selectedFilters) {
        mutableStateMapOf<String, Long>().apply { putAll(selectedFilters) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pocketuni_filter_more)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
            ) {
                groups.forEach { group ->
                    val options = group.infoList.filter { it.effectiveIdForGroup(group.key) > 0L }
                    if (options.isNotEmpty()) {
                        Text(group.name.ifBlank { group.key }, style = MaterialTheme.typography.labelLarge)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                            itemsIndexed(
                                options,
                                key = { idx, opt -> "${group.key}_${idx}_${opt.effectiveIdForGroup(group.key)}" },
                            ) { _, opt ->
                                val optId = opt.effectiveIdForGroup(group.key)
                                val selected = draft[group.key] == optId
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        if (selected) {
                                            draft.remove(group.key)
                                        } else {
                                            draft[group.key] = optId
                                        }
                                    },
                                    label = { Text(opt.name) },
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onApply(emptyMap()) }) {
                Text(stringResource(R.string.pocketuni_filter_reset))
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(draft.toMap()) }) {
                Text(stringResource(R.string.pocketuni_common_confirm))
            }
        },
    )
}
