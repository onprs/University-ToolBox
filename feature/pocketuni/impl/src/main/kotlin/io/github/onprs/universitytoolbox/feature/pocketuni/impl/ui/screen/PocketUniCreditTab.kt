package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuUserHomeStatsDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniCategoryDot
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniMetricTile
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.PocketUniRewardBadges
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.formatPocketUniNumber
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.pocketUniCategoryColors
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components.resolvePocketUniCreditUnit
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniCreditSubTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.asString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun PocketUniCreditTab(
    state: PocketUniHomeUiState,
    onSelectSubTab: (PocketUniCreditSubTab) -> Unit,
    onSelectModuleFilter: (moduleName: String?, moduleIds: List<Long>) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
) {
    when {
        state.isLoadingCredits && state.creditOverview == null -> LoadingStateView()
        state.creditsError != null && state.creditOverview == null -> ErrorStateView(
            title = stringResource(R.string.pocketuni_tab_credits),
            message = state.creditsError.asString(),
            onRetry = onRetry,
        )
        else -> CreditTabContent(
            state = state,
            onSelectSubTab = onSelectSubTab,
            onSelectModuleFilter = onSelectModuleFilter,
            onLoadMore = onLoadMore,
            onOpenActivity = onOpenActivity,
        )
    }
}

@Composable
private fun CreditTabContent(
    state: PocketUniHomeUiState,
    onSelectSubTab: (PocketUniCreditSubTab) -> Unit,
    onSelectModuleFilter: (moduleName: String?, moduleIds: List<Long>) -> Unit,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
) {
    val isActivityTab = state.creditSubTab == PocketUniCreditSubTab.ACTIVITY
    val modulesData = if (isActivityTab) state.activityCreditModules else state.applyCreditModules
    val modules = modulesData?.list.orEmpty()
    val selectedModuleName = if (isActivityTab) {
        state.selectedActivityCreditModuleName
    } else {
        state.selectedApplyCreditModuleName
    }
    val categoryOrder = state.creditCategoryOrder.ifEmpty { modules.map { it.name.trim() } }
    val unit = resolvePocketUniCreditUnit(state.creditUnit)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
    ) {
        state.creditOverview?.let { overview ->
            item(key = "overview") {
                CreditOverviewCard(
                    overview = overview,
                    homeStats = state.homeStats,
                    customCreditUnit = state.creditUnit,
                )
            }
        }
        item(key = "subtabs") {
            CreditCategorySwitchRow(
                selectedSubTab = state.creditSubTab,
                overview = state.creditOverview,
                onSelectSubTab = onSelectSubTab,
            )
        }
        if (modules.isNotEmpty()) {
            creditModuleSummaryItems(
                isActivityTab = isActivityTab,
                subTabKey = state.creditSubTab.name,
                modules = modules,
                subtotalCredit = modulesData?.credit ?: 0.0,
                creditUnit = state.creditUnit,
                resolvedUnit = unit,
                categoryOrder = categoryOrder,
                selectedModuleName = selectedModuleName,
                onSelectModuleFilter = onSelectModuleFilter,
            )
        }
        item(key = "records_header") {
            CreditRecordsSectionHeader(
                isActivityTab = isActivityTab,
                selectedModuleName = selectedModuleName,
                onClearModuleFilter = { onSelectModuleFilter(null, emptyList()) },
            )
        }
        val filterableModules = modules.filter { it.ids.isNotEmpty() && it.name.isNotBlank() }
        if (filterableModules.isNotEmpty()) {
            item(key = "records_module_chips") {
                CreditModuleFilterChipRow(
                    modules = filterableModules,
                    selectedModuleName = selectedModuleName,
                    categoryOrder = categoryOrder,
                    onSelectModuleFilter = onSelectModuleFilter,
                )
            }
        }
        if (state.isLoadingCreditRecords) {
            item(key = "records_loading") { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        }
        if (isActivityTab) {
            creditActivityRecordItems(state, categoryOrder, onLoadMore, onOpenActivity)
        } else {
            creditApplyRecordItems(state, categoryOrder, onLoadMore)
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.creditModuleSummaryItems(
    isActivityTab: Boolean,
    subTabKey: String,
    modules: List<PuCreditModuleDto>,
    subtotalCredit: Double,
    creditUnit: String,
    resolvedUnit: String,
    categoryOrder: List<String>,
    selectedModuleName: String?,
    onSelectModuleFilter: (moduleName: String?, moduleIds: List<Long>) -> Unit,
) {
    item(key = "modules_header") {
        val titleRes = if (isActivityTab) {
            R.string.pocketuni_credit_section_activity_modules
        } else {
            R.string.pocketuni_credit_section_apply_modules
        }
        val subtotal = subtotalCredit.takeIf { it > 0.0 }?.let {
            stringResource(R.string.pocketuni_credit_module_subtotal_with_unit, formatPocketUniNumber(it), resolvedUnit)
        }
        ToolboxSectionHeader(title = stringResource(titleRes), subtitle = subtotal)
    }
    itemsIndexed(modules, key = { idx, mod -> "mod_${subTabKey}_${idx}_${mod.name}" }) { _, mod ->
        CreditModuleCard(
            module = mod,
            creditUnit = creditUnit,
            categoryOrder = categoryOrder,
            isSelected = selectedModuleName == mod.name,
            onClick = if (mod.ids.isNotEmpty() && mod.name.isNotBlank()) {
                { onSelectModuleFilter(mod.name, mod.ids) }
            } else {
                null
            },
        )
    }
}

@Composable
private fun CreditModuleFilterChipRow(
    modules: List<PuCreditModuleDto>,
    selectedModuleName: String?,
    categoryOrder: List<String>,
    onSelectModuleFilter: (moduleName: String?, moduleIds: List<Long>) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        item(key = "credit_mod_all") {
            FilterChip(
                selected = selectedModuleName == null,
                onClick = { if (selectedModuleName != null) onSelectModuleFilter(null, emptyList()) },
                label = { Text(stringResource(R.string.pocketuni_category_all)) },
            )
        }
        itemsIndexed(modules, key = { idx, mod -> "chip_${idx}_${mod.name}" }) { _, mod ->
            val isSelected = selectedModuleName == mod.name
            FilterChip(
                selected = isSelected,
                onClick = { onSelectModuleFilter(mod.name, mod.ids) },
                leadingIcon = {
                    PocketUniCategoryDot(categoryName = mod.name, categoryOrder = categoryOrder)
                },
                label = { Text("${mod.name} (${formatPocketUniNumber(mod.credit)})") },
            )
        }
    }
}

@Composable
private fun CreditCategorySwitchRow(
    selectedSubTab: PocketUniCreditSubTab,
    overview: PuCreditOverviewDto?,
    onSelectSubTab: (PocketUniCreditSubTab) -> Unit,
) {
    val actLabel = if (overview != null) {
        stringResource(
            R.string.pocketuni_credit_tab_activity_with_value,
            formatPocketUniNumber(overview.activityCredit),
        )
    } else {
        stringResource(R.string.pocketuni_credit_activity)
    }
    val applyLabel = if (overview != null) {
        stringResource(
            R.string.pocketuni_credit_tab_apply_with_value,
            formatPocketUniNumber(overview.applyCredit),
        )
    } else {
        stringResource(R.string.pocketuni_credit_apply)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small)) {
        FilterChip(
            selected = selectedSubTab == PocketUniCreditSubTab.ACTIVITY,
            onClick = { onSelectSubTab(PocketUniCreditSubTab.ACTIVITY) },
            label = { Text(actLabel) },
        )
        FilterChip(
            selected = selectedSubTab == PocketUniCreditSubTab.APPLY,
            onClick = { onSelectSubTab(PocketUniCreditSubTab.APPLY) },
            label = { Text(applyLabel) },
        )
    }
}

@Composable
private fun CreditRecordsSectionHeader(
    isActivityTab: Boolean,
    selectedModuleName: String?,
    onClearModuleFilter: () -> Unit,
) {
    val titleRes = if (isActivityTab) {
        R.string.pocketuni_credit_tab_activity_records
    } else {
        R.string.pocketuni_credit_tab_apply_records
    }
    val subtitle = selectedModuleName?.let {
        stringResource(R.string.pocketuni_credit_filtered_by_module, it)
    }
    ToolboxSectionHeader(
        title = stringResource(titleRes),
        subtitle = subtitle,
        trailingContent = if (selectedModuleName != null) {
            {
                TextButton(onClick = onClearModuleFilter) {
                    Text(stringResource(R.string.pocketuni_credit_clear_module_filter))
                }
            }
        } else {
            null
        },
    )
}

private fun LazyListScope.creditActivityRecordItems(
    state: PocketUniHomeUiState,
    categoryOrder: List<String>,
    onLoadMore: () -> Unit,
    onOpenActivity: (Long, String) -> Unit,
) {
    if (state.creditActivities.isEmpty() && !state.isLoadingCreditRecords) {
        item(key = "empty_act") {
            EmptyStateView(title = stringResource(R.string.pocketuni_credit_empty_records))
        }
        return
    }
    itemsIndexed(
        state.creditActivities,
        key = { idx, rec -> "act_${idx}_${rec.id}_${rec.finishAt}" },
    ) { _, record ->
        val categoryLabel = state.activityCategories[record.id]?.displayLabel
            ?.ifBlank { null }
            ?: state.selectedActivityCreditModuleName.orEmpty()
        CreditActivityRecordCard(
            record = record,
            categoryLabel = categoryLabel,
            categoryOrder = categoryOrder,
            creditUnit = state.creditUnit,
            onClick = if (record.id > 0L) {
                { onOpenActivity(record.id, record.name) }
            } else {
                null
            },
        )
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

private fun LazyListScope.creditApplyRecordItems(
    state: PocketUniHomeUiState,
    categoryOrder: List<String>,
    onLoadMore: () -> Unit,
) {
    if (state.creditApplies.isEmpty() && !state.isLoadingCreditRecords) {
        item(key = "empty_apply") {
            EmptyStateView(title = stringResource(R.string.pocketuni_credit_empty_records))
        }
        return
    }
    itemsIndexed(state.creditApplies, key = { idx, _ -> "apply_$idx" }) { _, apply ->
        CreditApplyRecordCard(
            item = apply,
            fallbackCategory = state.selectedApplyCreditModuleName.orEmpty(),
            categoryOrder = categoryOrder,
            creditUnit = state.creditUnit,
        )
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
private fun CreditOverviewCard(
    overview: PuCreditOverviewDto,
    homeStats: PuUserHomeStatsDto?,
    customCreditUnit: String,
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
            ) {
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_total),
                    value = formatPocketUniNumber(overview.totalCredit),
                    modifier = Modifier.weight(1f),
                )
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_activity),
                    value = formatPocketUniNumber(overview.activityCredit),
                    modifier = Modifier.weight(1f),
                )
                PocketUniMetricTile(
                    label = stringResource(R.string.pocketuni_credit_apply),
                    value = formatPocketUniNumber(overview.applyCredit),
                    modifier = Modifier.weight(1f),
                )
            }
            CreditOverviewSupplementLines(
                overview = overview,
                homeStats = homeStats,
                customCreditUnit = customCreditUnit,
            )
        }
    }
}

@Composable
private fun CreditOverviewSupplementLines(
    overview: PuCreditOverviewDto,
    homeStats: PuUserHomeStatsDto?,
    customCreditUnit: String,
) {
    val lines = buildCreditOverviewLines(overview, homeStats, customCreditUnit)
    if (lines.isEmpty()) return
    HorizontalDivider()
    lines.forEach { line ->
        Text(
            text = line,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun buildCreditOverviewLines(
    overview: PuCreditOverviewDto,
    homeStats: PuUserHomeStatsDto?,
    customCreditUnit: String,
): List<String> {
    val defaultUnit = stringResource(R.string.pocketuni_credit_unit_default)
    val extraStats = buildHomeExtraStatsLine(homeStats)
    return buildList {
        customCreditUnit.trim().takeIf { it.isNotEmpty() && it != defaultUnit }?.let {
            add(stringResource(R.string.pocketuni_credit_unit_label, it))
        }
        if (overview.basicCredit > 0.0 || overview.appendCredit > 0.0) {
            add(
                stringResource(
                    R.string.pocketuni_credit_basic_append,
                    formatPocketUniNumber(overview.basicCredit),
                    formatPocketUniNumber(overview.appendCredit),
                ),
            )
        }
        val convert = overview.convertCredit
        if (convert.totalCredit > 0.0 && convert.totalCredit != overview.totalCredit) {
            add(
                stringResource(
                    R.string.pocketuni_credit_converted,
                    formatPocketUniNumber(convert.totalCredit),
                    formatPocketUniNumber(convert.activityCredit),
                    formatPocketUniNumber(convert.applyCredit),
                ),
            )
        }
        if (extraStats.isNotBlank()) add(extraStats)
        if (overview.pai.rank > 0) {
            add(stringResource(R.string.pocketuni_credit_rank, overview.pai.rank, overview.pai.over))
        }
        if (overview.activityTime > 0.0 || overview.activityCount > 0) {
            add(stringResource(R.string.pocketuni_credit_hours, overview.activityTime, overview.activityCount))
        }
    }
}

@Composable
private fun buildHomeExtraStatsLine(homeStats: PuUserHomeStatsDto?): String {
    if (homeStats == null) return ""
    return buildList {
        if (homeStats.puAmount > 0.0) {
            add(stringResource(R.string.pocketuni_credit_pu_beans, formatPocketUniNumber(homeStats.puAmount)))
        }
        if (homeStats.cx.isNotBlank()) {
            add(stringResource(R.string.pocketuni_credit_integrity, homeStats.cx))
        }
    }.joinToString(" · ")
}

@Composable
private fun CreditModuleCard(
    module: PuCreditModuleDto,
    creditUnit: String,
    categoryOrder: List<String>,
    isSelected: Boolean,
    onClick: (() -> Unit)?,
) {
    val categoryColors = pocketUniCategoryColors(module.name, categoryOrder)
    val containerColor = if (isSelected) {
        categoryColors.container.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val border = if (isSelected) {
        BorderStroke(1.5.dp, categoryColors.dot)
    } else {
        CardDefaults.outlinedCardBorder()
    }
    val cardColors = CardDefaults.outlinedCardColors(containerColor = containerColor)
    if (onClick != null) {
        OutlinedCard(
            onClick = onClick,
            colors = cardColors,
            border = border,
            modifier = Modifier.fillMaxWidth(),
        ) {
            CreditModuleCardBody(module, creditUnit, categoryOrder)
        }
    } else {
        OutlinedCard(
            colors = cardColors,
            border = border,
            modifier = Modifier.fillMaxWidth(),
        ) {
            CreditModuleCardBody(module, creditUnit, categoryOrder)
        }
    }
}

@Composable
private fun CreditModuleCardBody(module: PuCreditModuleDto, creditUnit: String, categoryOrder: List<String>) {
    val unit = resolvePocketUniCreditUnit(creditUnit)
    val categoryColors = pocketUniCategoryColors(module.name, categoryOrder)
    val badgeContainer = if (module.credit > 0.0) categoryColors.container else MaterialTheme.colorScheme.surfaceVariant
    val badgeContent = if (module.credit > 0.0) categoryColors.content else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(ToolboxSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PocketUniCategoryDot(categoryName = module.name, categoryOrder = categoryOrder)
            Text(
                text = module.name,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            ToolboxStatusBadge(
                text = stringResource(
                    R.string.pocketuni_credit_amount_with_unit,
                    formatPocketUniNumber(module.credit),
                    unit,
                ),
                containerColor = badgeContainer,
                contentColor = badgeContent,
            )
        }
        module.children.forEach { child ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = ToolboxSpacing.medium),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = child.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(
                        R.string.pocketuni_credit_amount_with_unit,
                        formatPocketUniNumber(child.credit),
                        unit,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreditActivityRecordCard(
    record: PuCreditActivityRecordDto,
    categoryLabel: String,
    categoryOrder: List<String>,
    creditUnit: String,
    onClick: (() -> Unit)?,
) {
    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Text(text = record.name, style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                PocketUniRewardBadges(
                    credit = record.credit,
                    puAmount = record.puAmount,
                    creditUnit = creditUnit,
                    categoryLabel = categoryLabel,
                    categoryOrder = categoryOrder,
                    earnedStyle = true,
                )
                if (record.finishStatus.isNotBlank()) {
                    ToolboxStatusBadge(
                        text = record.finishStatus,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            val meta = buildList {
                if (record.isSignIn.isNotBlank() && record.isSignOut.isNotBlank()) {
                    add(stringResource(R.string.pocketuni_credit_sign_status, record.isSignIn, record.isSignOut))
                }
                val ts = record.finishAt.ifBlank { record.startTime }
                if (ts.isNotBlank()) add(ts)
                if (record.limitStr.isNotBlank()) add(record.limitStr)
            }.joinToString(" · ")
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
                    text = stringResource(R.string.pocketuni_credit_no_credit_reason, reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
    if (onClick != null) {
        ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) { content() }
    } else {
        ElevatedCard(modifier = Modifier.fillMaxWidth()) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreditApplyRecordCard(
    item: JsonObject,
    fallbackCategory: String,
    categoryOrder: List<String>,
    creditUnit: String,
) {
    val title = item.firstNonBlankString("name", "title", "projectName") ?: "-"
    val creditVal = (item["credit"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
    val categoryLabel = item.firstNonBlankString("categoryName", "moduleName", "typeName") ?: fallbackCategory
    val status = item.firstNonBlankString("statusName", "finishStatus").orEmpty()
    val time = item.firstNonBlankString("createdAt", "finishAt").orEmpty()

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ToolboxSpacing.extraSmall),
            ) {
                PocketUniRewardBadges(
                    credit = creditVal,
                    puAmount = 0.0,
                    creditUnit = creditUnit,
                    categoryLabel = categoryLabel,
                    categoryOrder = categoryOrder,
                    earnedStyle = true,
                )
                if (status.isNotBlank()) {
                    ToolboxStatusBadge(
                        text = status,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            if (time.isNotBlank()) {
                Text(
                    text = time,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

internal fun JsonObject.firstNonBlankString(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
}
