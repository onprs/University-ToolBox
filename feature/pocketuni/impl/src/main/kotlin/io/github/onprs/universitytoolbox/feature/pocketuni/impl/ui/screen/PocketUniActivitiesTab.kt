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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterOptionDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniActivityCard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniCategoryDot
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.CATEGORY_FILTER_KEY
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.SUB_CATEGORY_FILTER_KEY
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
    val moreGroups = state.moreFilterGroups
    val moreGroupKeys = remember(moreGroups) { moreGroups.mapTo(HashSet()) { it.key } }

    Column(modifier = Modifier.fillMaxSize()) {
        ActivitySearchAndFilterBar(
            state = state,
            moreGroups = moreGroups,
            onSearchChange = onSearchChange,
            onSearchSubmit = onSearchSubmit,
            onSelectCategory = { categoryId ->
                val updated = state.selectedFilters
                    .minus(CATEGORY_FILTER_KEY)
                    .let { base ->
                        if (SUB_CATEGORY_FILTER_KEY !in moreGroupKeys) {
                            base.minus(SUB_CATEGORY_FILTER_KEY)
                        } else {
                            base
                        }
                    }
                    .let { base -> if (categoryId != null) base + (CATEGORY_FILTER_KEY to categoryId) else base }
                onUpdateFilters(state.statusFilter, state.sortOption, updated)
            },
            onSelectSubCategory = { subCategoryId ->
                val updated = state.selectedFilters
                    .minus(SUB_CATEGORY_FILTER_KEY)
                    .let { base ->
                        if (subCategoryId != null) base + (SUB_CATEGORY_FILTER_KEY to subCategoryId) else base
                    }
                onUpdateFilters(state.statusFilter, state.sortOption, updated)
            },
            onSelectStatus = { status ->
                onUpdateFilters(status, state.sortOption, state.selectedFilters)
            },
            onSelectSort = { sort ->
                onUpdateFilters(state.statusFilter, sort, state.selectedFilters)
            },
            onRemoveDynamicFilter = { key ->
                onUpdateFilters(state.statusFilter, state.sortOption, state.selectedFilters - key)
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

    if (showFilterDialog && moreGroups.isNotEmpty()) {
        val currentMoreFilters = state.selectedFilters.filterKeys { it in moreGroupKeys }
        ActivityDynamicFilterDialog(
            groups = moreGroups,
            selectedFilters = currentMoreFilters,
            onApply = { updatedMore ->
                showFilterDialog = false
                val preservedTopFilters = state.selectedFilters.filterKeys { it !in moreGroupKeys }
                onUpdateFilters(state.statusFilter, state.sortOption, preservedTopFilters + updatedMore)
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
    val categoryOrder = state.creditCategoryOrder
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
                val categoryLabel = state.activityCategories[item.id]?.displayLabel.orEmpty()
                PocketUniActivityCard(
                    item = item,
                    onClick = { onOpenActivity(item.id, item.name) },
                    categoryLabel = categoryLabel,
                    categoryOrder = categoryOrder,
                    creditUnit = state.creditUnit,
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
    moreGroups: List<PuActivityFilterGroupDto>,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onSelectCategory: (Long?) -> Unit,
    onSelectSubCategory: (Long?) -> Unit,
    onSelectStatus: (Int) -> Unit,
    onSelectSort: (Int) -> Unit,
    onRemoveDynamicFilter: (String) -> Unit,
    onOpenMoreFilters: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.extraSmall),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        ActivitySearchInputRow(
            keyword = state.searchKeyword,
            hasMoreFilters = moreGroups.isNotEmpty(),
            activeFilterCount = state.activeMoreFilterCount,
            onSearchChange = onSearchChange,
            onSearchSubmit = onSearchSubmit,
            onOpenMoreFilters = onOpenMoreFilters,
        )
        if (state.creditCategoryOptions.isNotEmpty()) {
            ActivityCreditCategoryRow(
                options = state.creditCategoryOptions,
                selectedCategoryId = state.selectedFilters[CATEGORY_FILTER_KEY],
                categoryOrder = state.creditCategoryOrder,
                onSelectCategory = onSelectCategory,
            )
        }
        if (state.subCategoryOptions.isNotEmpty()) {
            ActivitySubCategoryRow(
                options = state.subCategoryOptions,
                selectedSubCategoryId = state.selectedFilters[SUB_CATEGORY_FILTER_KEY],
                onSelectSubCategory = onSelectSubCategory,
            )
        }
        ActivityPresetChipRows(
            statusFilter = state.statusFilter,
            sortOption = state.sortOption,
            onSelectStatus = onSelectStatus,
            onSelectSort = onSelectSort,
        )
        ActivityActiveDynamicFilterRow(
            moreGroups = moreGroups,
            selectedFilters = state.selectedFilters,
            onRemoveDynamicFilter = onRemoveDynamicFilter,
        )
    }
}

@Composable
private fun ActivityCreditCategoryRow(
    options: List<PuActivityFilterOptionDto>,
    selectedCategoryId: Long?,
    categoryOrder: List<String>,
    onSelectCategory: (Long?) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        item(key = "cat_all") {
            FilterChip(
                selected = selectedCategoryId == null,
                onClick = { if (selectedCategoryId != null) onSelectCategory(null) },
                label = { Text(stringResource(R.string.pocketuni_category_all)) },
            )
        }
        itemsIndexed(
            options,
            key = { idx, opt -> "cat_${idx}_${opt.effectiveIdForGroup(CATEGORY_FILTER_KEY)}" },
        ) { _, opt ->
            val optId = opt.effectiveIdForGroup(CATEGORY_FILTER_KEY)
            val isSelected = selectedCategoryId == optId
            FilterChip(
                selected = isSelected,
                onClick = { onSelectCategory(if (isSelected) null else optId) },
                leadingIcon = {
                    PocketUniCategoryDot(categoryName = opt.name, categoryOrder = categoryOrder)
                },
                label = { Text(opt.name) },
            )
        }
    }
}

@Composable
private fun ActivitySubCategoryRow(
    options: List<PuActivityFilterOptionDto>,
    selectedSubCategoryId: Long?,
    onSelectSubCategory: (Long?) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        item(key = "subcat_all") {
            FilterChip(
                selected = selectedSubCategoryId == null,
                onClick = { if (selectedSubCategoryId != null) onSelectSubCategory(null) },
                label = { Text(stringResource(R.string.pocketuni_subcategory_all)) },
            )
        }
        itemsIndexed(
            options,
            key = { idx, opt -> "subcat_${idx}_${opt.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY)}" },
        ) { _, opt ->
            val optId = opt.effectiveIdForGroup(SUB_CATEGORY_FILTER_KEY)
            val isSelected = selectedSubCategoryId == optId
            FilterChip(
                selected = isSelected,
                onClick = { onSelectSubCategory(if (isSelected) null else optId) },
                label = { Text(opt.name) },
            )
        }
    }
}

@Composable
private fun ActivitySearchInputRow(
    keyword: String,
    hasMoreFilters: Boolean,
    activeFilterCount: Int,
    onSearchChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onOpenMoreFilters: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = keyword,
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
            FilterChip(
                selected = activeFilterCount > 0,
                onClick = onOpenMoreFilters,
                leadingIcon = {
                    Icon(imageVector = Icons.Outlined.FilterList, contentDescription = null)
                },
                label = {
                    val text = if (activeFilterCount == 0) {
                        stringResource(R.string.pocketuni_filter_more)
                    } else {
                        stringResource(R.string.pocketuni_filter_more_count, activeFilterCount)
                    }
                    Text(text)
                },
            )
        }
    }
}

@Composable
private fun ActivityPresetChipRows(
    statusFilter: Int,
    sortOption: Int,
    onSelectStatus: (Int) -> Unit,
    onSelectSort: (Int) -> Unit,
) {
    val statusOptions = listOf(
        0 to R.string.pocketuni_filter_all,
        1 to R.string.pocketuni_filter_upcoming,
        2 to R.string.pocketuni_filter_ongoing,
        3 to R.string.pocketuni_filter_ended,
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        items(statusOptions, key = { it.first }) { (code, labelRes) ->
            FilterChip(
                selected = statusFilter == code,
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
                selected = sortOption == code,
                onClick = { onSelectSort(code) },
                label = { Text(stringResource(labelRes)) },
            )
        }
    }
}

@Composable
private fun ActivityActiveDynamicFilterRow(
    moreGroups: List<PuActivityFilterGroupDto>,
    selectedFilters: Map<String, Long>,
    onRemoveDynamicFilter: (String) -> Unit,
) {
    val activeLabels = remember(moreGroups, selectedFilters) {
        selectedFilters.mapNotNull { (key, optId) ->
            val group = moreGroups.firstOrNull { it.key == key } ?: return@mapNotNull null
            val option = group.infoList.firstOrNull { it.effectiveIdForGroup(key) == optId }
            val optionName = option?.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val groupName = group.name.takeIf { it.isNotBlank() }
            key to if (groupName != null) "$groupName：$optionName" else optionName
        }
    }
    if (activeLabels.isEmpty()) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        items(activeLabels, key = { it.first }) { (key, label) ->
            FilterChip(
                selected = true,
                onClick = { onRemoveDynamicFilter(key) },
                label = { Text("$label ×") },
            )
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
