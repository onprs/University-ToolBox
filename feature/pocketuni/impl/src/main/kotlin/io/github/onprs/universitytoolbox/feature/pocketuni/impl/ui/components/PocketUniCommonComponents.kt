package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.github.onprs.universitytoolbox.core.designsystem.component.ToolboxStatusBadge
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxRadius
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxSpacing
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityListItemDto
import java.util.Locale

/** 解析当前展示用的学分单位，学校未自定义时回退到默认「学分」。 */
@Composable
fun resolvePocketUniCreditUnit(creditUnit: String): String =
    creditUnit.trim().ifBlank { stringResource(R.string.pocketuni_credit_unit_default) }

/** 格式化第二课堂学分或银豆数值，去除多余小数尾零。 */
fun formatPocketUniNumber(value: Double): String {
    val formatted = String.format(Locale.US, "%.2f", value)
    return if ('.' in formatted) {
        formatted.trimEnd('0').trimEnd('.')
    } else {
        formatted
    }
}

/**
 * 统一展示活动的学分类别、学分数值与 PU 银豆徽章：
 * - 已知学分类别且有学分时，合并为同色绑定徽章（如「思想政治与道德修养 · 1 兑换学时」）；
 * - 已知学分类别但无学分时，分别展示类别色标与无学分状态；
 * - 未知学分类别时，直接展示学分或无学分徽章。
 */
@Composable
fun PocketUniRewardBadges(
    credit: Double,
    puAmount: Double,
    creditUnit: String = "",
    categoryLabel: String = "",
    categoryOrder: List<String> = emptyList(),
    earnedStyle: Boolean = false,
    showNoCreditWhenZero: Boolean = true,
) {
    val unit = resolvePocketUniCreditUnit(creditUnit)
    val cleanCategory = categoryLabel.trim()
    val formattedCredit = formatPocketUniNumber(credit)

    when {
        cleanCategory.isNotEmpty() && credit > 0.0 -> {
            val colors = pocketUniCategoryColors(cleanCategory, categoryOrder)
            val textRes = if (earnedStyle) {
                R.string.pocketuni_credit_category_earned_badge
            } else {
                R.string.pocketuni_credit_category_amount_badge
            }
            ToolboxStatusBadge(
                text = stringResource(textRes, cleanCategory, formattedCredit, unit),
                containerColor = colors.container,
                contentColor = colors.content,
            )
        }
        cleanCategory.isNotEmpty() -> {
            val colors = pocketUniCategoryColors(cleanCategory, categoryOrder)
            ToolboxStatusBadge(
                text = cleanCategory,
                containerColor = colors.container,
                contentColor = colors.content,
            )
            if (showNoCreditWhenZero) {
                ZeroCreditBadge(earnedStyle = earnedStyle)
            }
        }
        credit > 0.0 -> {
            val textRes = if (earnedStyle) {
                R.string.pocketuni_credit_earned_with_unit
            } else {
                R.string.pocketuni_credit_amount_with_unit
            }
            ToolboxStatusBadge(
                text = stringResource(textRes, formattedCredit, unit),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        showNoCreditWhenZero -> ZeroCreditBadge(earnedStyle = earnedStyle)
    }

    if (puAmount > 0.0) {
        val beanRes = if (earnedStyle) {
            R.string.pocketuni_pu_bean_earned_badge
        } else {
            R.string.pocketuni_pu_bean_badge
        }
        ToolboxStatusBadge(
            text = stringResource(beanRes, formatPocketUniNumber(puAmount)),
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

@Composable
private fun ZeroCreditBadge(earnedStyle: Boolean) {
    val labelRes = if (earnedStyle) {
        R.string.pocketuni_credit_not_earned_badge
    } else {
        R.string.pocketuni_credit_none_badge
    }
    ToolboxStatusBadge(
        text = stringResource(labelRes),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 通用的第二课堂活动摘要卡片，用于活动广场、收藏与待办列表。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PocketUniActivityCard(
    item: PuActivityListItemDto,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    categoryLabel: String = "",
    categoryOrder: List<String> = emptyList(),
    creditUnit: String = "",
) {
    ElevatedCard(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ToolboxSpacing.medium),
            horizontalArrangement = Arrangement.spacedBy(ToolboxSpacing.medium),
            verticalAlignment = Alignment.Top,
        ) {
            if (item.logo.isNotBlank()) {
                AsyncImage(
                    model = item.logo,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(ToolboxRadius.button)),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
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
                    if (item.statusName.isNotBlank()) {
                        ToolboxStatusBadge(
                            text = item.statusName,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
                val quotaText = if (item.allowUserCount > 0) {
                    stringResource(R.string.pocketuni_quota_badge, item.joinUserCount, item.allowUserCount)
                } else {
                    stringResource(R.string.pocketuni_quota_unlimited, item.joinUserCount)
                }
                val timeText = when {
                    item.joinStartTime.isNotBlank() ->
                        stringResource(R.string.pocketuni_card_join_time, item.joinStartTime)
                    item.startTime.isNotBlank() ->
                        stringResource(R.string.pocketuni_card_event_time, item.startTime)
                    else -> ""
                }
                val metaLine = listOf(quotaText, timeText).filter { it.isNotBlank() }.joinToString(" · ")
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 紧凑指标展示块，用于学分与抢活动统计面板。
 */
@Composable
fun PocketUniMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
