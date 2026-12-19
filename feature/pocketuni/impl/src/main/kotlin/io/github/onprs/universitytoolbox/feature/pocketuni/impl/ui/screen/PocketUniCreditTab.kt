package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxSectionHeader
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.core.ui.EmptyStateView
import io.github.onprs.universitytoolbox.core.ui.ErrorStateView
import io.github.onprs.universitytoolbox.core.ui.LoadingStateView
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditActivityRecordDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditModuleDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuCreditOverviewDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniMetricTile
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniCreditSubTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun PocketUniCreditTab(
    state: PocketUniHomeUiState,
    onSelectSubTab: (PocketUniCreditSubTab) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    when {
        state.isLoadingCredits && state.creditOverview == null -> LoadingStateView()
        state.creditsError != null && state.creditOverview == null -> ErrorStateView(
            title = stringResource(R.string.pocketuni_tab_credits),
            message = state.creditsError.asString(),
            onRetry = onRetry,
        )
        else -> {
            val modules = if (state.creditSubTab == PocketUniCreditSubTab.ACTIVITY) {
                state.activityCreditModules?.list.orEmpty()
            } else {
                state.applyCreditModules?.list.orEmpty()
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(ToolboxSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
            ) {
                state.creditOverview?.let { overview ->
                    item(key = "overview") { CreditOverviewCard(overview) }
                }
                item(key = "subtabs") {
                    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
                        FilterChip(
                            selected = state.creditSubTab == PocketUniCreditSubTab.ACTIVITY,
                            onClick = { onSelectSubTab(PocketUniCreditSubTab.ACTIVITY) },
                            label = { Text(stringResource(R.string.pocketuni_credit_tab_activity_records)) },
                        )
                        FilterChip(
                            selected = state.creditSubTab == PocketUniCreditSubTab.APPLY,
                            onClick = { onSelectSubTab(PocketUniCreditSubTab.APPLY) },
                            label = { Text(stringResource(R.string.pocketuni_credit_tab_apply_records)) },
                        )
                    }
                }
                if (modules.isNotEmpty()) {
                    item(key = "modules_header") {
                        ToolboxSectionHeader(title = stringResource(R.string.pocketuni_credit_section_modules))
                    }
                    itemsIndexed(modules, key = { idx, mod -> "mod_${idx}_${mod.name}" }) { _, mod ->
                        CreditModuleCard(mod)
                    }
                }
                if (state.creditSubTab == PocketUniCreditSubTab.ACTIVITY) {
                    creditActivityRecordItems(state = state, onLoadMore = onLoadMore)
                } else {
                    creditApplyRecordItems(state = state, onLoadMore = onLoadMore)
                }
            }
        }
    }
}

private fun LazyListScope.creditActivityRecordItems(state: PocketUniHomeUiState, onLoadMore: () -> Unit) {
    if (state.creditActivities.isEmpty()) {
        item(key = "empty_act") {
            EmptyStateView(title = stringResource(R.string.pocketuni_credit_empty_records))
        }
        return
    }
    itemsIndexed(
        state.creditActivities,
        key = { idx, rec -> "act_${idx}_${rec.id}_${rec.finishAt}" },
    ) { _, record ->
        CreditActivityRecordCard(record)
    }
    if (state.hasMoreCreditActivities) {
        item(key = "load_more_act") {
            FilledTonalButton(
                onClick = onLoadMore,
                enabled = !state.isLoadingMoreCredits,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pocketuni_load_more))
            }
        }
    }
}

private fun LazyListScope.creditApplyRecordItems(state: PocketUniHomeUiState, onLoadMore: () -> Unit) {
    if (state.creditApplies.isEmpty()) {
        item(key = "empty_apply") {
            EmptyStateView(title = stringResource(R.string.pocketuni_credit_empty_records))
        }
        return
    }
    itemsIndexed(state.creditApplies, key = { idx, _ -> "apply_$idx" }) { _, apply ->
        CreditApplyRecordCard(apply)
    }
    if (state.hasMoreCreditApplies) {
        item(key = "load_more_apply") {
            FilledTonalButton(
                onClick = onLoadMore,
                enabled = !state.isLoadingMoreCredits,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.pocketuni_load_more))
            }
        }
    }
}

@Composable
private fun CreditOverviewCard(overview: PuCreditOverviewDto) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_total),
                    value = String.format(Locale.US, "%.2f", overview.totalCredit),
                    modifier = Modifier.weight(1f),
                )
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_activity),
                    value = String.format(Locale.US, "%.2f", overview.activityCredit),
                    modifier = Modifier.weight(1f),
                )
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_apply),
                    value = String.format(Locale.US, "%.2f", overview.applyCredit),
                    modifier = Modifier.weight(1f),
                )
            }
            if (overview.pai.rank > 0) {
                Text(
                    text = stringResource(R.string.pocketuni_credit_rank, overview.pai.rank, overview.pai.over),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(
                    R.string.pocketuni_credit_hours,
                    overview.activityTime,
                    overview.activityCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CreditModuleCard(module: PuCreditModuleDto) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = module.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                ToolboxStatusBadge(
                    text = stringResource(R.string.pocketuni_credit_badge, module.credit),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            module.children.forEach { child ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = ToolboxSpacing.small),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = child.name,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = String.format(Locale.US, "%.2f", child.credit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun CreditActivityRecordCard(record: PuCreditActivityRecordDto) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = record.name,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                ToolboxStatusBadge(
                    text = stringResource(R.string.pocketuni_credit_badge, record.credit),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            val meta = listOf(record.finishStatus, record.finishAt.ifBlank { record.startTime })
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val reason = record.noCreditReason.ifBlank { record.finishReason }
            if (reason.isNotBlank()) {
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun CreditApplyRecordCard(item: JsonObject) {
    val title = (item["name"] as? JsonPrimitive)?.contentOrNull
        ?: (item["title"] as? JsonPrimitive)?.contentOrNull
        ?: (item["projectName"] as? JsonPrimitive)?.contentOrNull
        ?: "-"
    val credit = (item["credit"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val status = (item["statusName"] as? JsonPrimitive)?.contentOrNull
        ?: (item["finishStatus"] as? JsonPrimitive)?.contentOrNull
        ?: ""
    val time = (item["createdAt"] as? JsonPrimitive)?.contentOrNull
        ?: (item["finishAt"] as? JsonPrimitive)?.contentOrNull
        ?: ""

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (credit.isNotBlank()) {
                    Text(
                        text = "+$credit",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            val subtitle = listOf(status, time).filter { it.isNotBlank() }.joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
