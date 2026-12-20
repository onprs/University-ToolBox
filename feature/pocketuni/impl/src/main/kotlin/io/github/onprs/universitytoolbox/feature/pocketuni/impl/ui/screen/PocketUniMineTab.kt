package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMyActivityDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniActivityCard
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniRewardBadges
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniMineCategory
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString

@Composable
internal fun PocketUniMineTab(
    state: PocketUniHomeUiState,
    onSelectCategory: (PocketUniMineCategory) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
) {
    val categories = listOf(
        PocketUniMineCategory.JOINED to R.string.pocketuni_mine_joined,
        PocketUniMineCategory.SIGN_IN_TODO to R.string.pocketuni_mine_sign_in,
        PocketUniMineCategory.SIGN_OUT_TODO to R.string.pocketuni_mine_sign_out,
        PocketUniMineCategory.CAN_SIGN to R.string.pocketuni_mine_can_sign,
        PocketUniMineCategory.COLLECTED to R.string.pocketuni_mine_collected,
    )
    val isCurrentEmpty = if (state.mineCategory == PocketUniMineCategory.JOINED) {
        state.myActivities.isEmpty()
    } else {
        state.mineGenericItems.isEmpty()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = ToolboxSpacing.medium, vertical = ToolboxSpacing.small),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
        ) {
            items(categories, key = { it.first.name }) { (category, labelRes) ->
                FilterChip(
                    selected = state.mineCategory == category,
                    onClick = { onSelectCategory(category) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }

        when {
            state.isLoadingMine && isCurrentEmpty -> LoadingStateView(modifier = Modifier.weight(1f))
            state.mineError != null && isCurrentEmpty -> ErrorStateView(
                title = stringResource(R.string.pocketuni_mine_empty),
                message = state.mineError.asString(),
                onRetry = onRetry,
                modifier = Modifier.weight(1f),
            )
            isCurrentEmpty -> EmptyStateView(
                title = stringResource(R.string.pocketuni_mine_empty),
                modifier = Modifier.weight(1f),
            )
            else -> MineCategoryList(
                state = state,
                onRetry = onRetry,
                onLoadMore = onLoadMore,
                onOpenActivity = onOpenActivity,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MineCategoryList(
    state: PocketUniHomeUiState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val categoryOrder = state.creditCategoryOrder
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
    ) {
        if (state.mineCategory == PocketUniMineCategory.JOINED) {
            itemsIndexed(state.myActivities, key = { idx, item -> "my_${idx}_${item.id}" }) { _, item ->
                MyActivityCard(
                    item = item,
                    categoryLabel = state.activityCategories[item.id]?.displayLabel.orEmpty(),
                    categoryOrder = categoryOrder,
                    creditUnit = state.creditUnit,
                    onClick = { onOpenActivity(item.id, item.name) },
                )
            }
        } else {
            itemsIndexed(state.mineGenericItems, key = { idx, item -> "mine_${idx}_${item.id}" }) { _, item ->
                PocketUniActivityCard(
                    item = item,
                    categoryLabel = state.activityCategories[item.id]?.displayLabel.orEmpty(),
                    categoryOrder = categoryOrder,
                    creditUnit = state.creditUnit,
                    onClick = { onOpenActivity(item.id, item.name) },
                )
            }
        }
        state.mineError?.let { err ->
            item(key = "mine_page_error") {
                PaginationErrorRow(
                    message = err.asString(),
                    onRetry = if (state.isMinePaginationError) onLoadMore else onRetry,
                )
            }
        }
        if (state.hasMoreMine) {
            item(key = "mine_load_more") {
                FilledTonalButton(
                    onClick = onLoadMore,
                    enabled = !state.isLoadingMine,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.pocketuni_load_more))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MyActivityCard(
    item: PuMyActivityDto,
    categoryLabel: String,
    categoryOrder: List<String>,
    creditUnit: String,
    onClick: () -> Unit,
) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Text(
                text = item.name.ifBlank { "#${item.id}" },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                PocketUniRewardBadges(
                    credit = item.credit,
                    puAmount = item.puAmount,
                    creditUnit = creditUnit,
                    categoryLabel = categoryLabel,
                    categoryOrder = categoryOrder,
                )
            }
            if (item.address.isNotBlank()) {
                Text(
                    text = item.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val timeRange = listOf(item.startTime, item.endTime).filter { it.isNotBlank() }.joinToString(" ~ ")
            if (timeRange.isNotBlank()) {
                Text(
                    text = timeRange,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
