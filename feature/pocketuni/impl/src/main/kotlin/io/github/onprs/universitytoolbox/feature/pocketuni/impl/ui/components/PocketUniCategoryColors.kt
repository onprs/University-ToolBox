package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/** 单个学分类别对应的徽章与圆点配色。 */
data class PocketUniCategoryColors(val container: Color, val content: Color, val dot: Color)

private val LIGHT_CATEGORY_PALETTE = listOf(
    PocketUniCategoryColors(container = Color(0xFFFDE8E8), content = Color(0xFF9B1C1C), dot = Color(0xFFDC2626)),
    PocketUniCategoryColors(container = Color(0xFFDEF7EC), content = Color(0xFF03543F), dot = Color(0xFF059669)),
    PocketUniCategoryColors(container = Color(0xFFEDEBFE), content = Color(0xFF5521B5), dot = Color(0xFF7C3AED)),
    PocketUniCategoryColors(container = Color(0xFFE1EFFE), content = Color(0xFF1E429F), dot = Color(0xFF2563EB)),
    PocketUniCategoryColors(container = Color(0xFFFEF3C7), content = Color(0xFF92400E), dot = Color(0xFFD97706)),
    PocketUniCategoryColors(container = Color(0xFFD5F5F6), content = Color(0xFF05505C), dot = Color(0xFF0891B2)),
)

private val DARK_CATEGORY_PALETTE = listOf(
    PocketUniCategoryColors(container = Color(0xFF4A1D1F), content = Color(0xFFF8B4B4), dot = Color(0xFFF87171)),
    PocketUniCategoryColors(container = Color(0xFF143A2B), content = Color(0xFF84E1BC), dot = Color(0xFF34D399)),
    PocketUniCategoryColors(container = Color(0xFF2E1E4F), content = Color(0xFFCABFFD), dot = Color(0xFFA78BFA)),
    PocketUniCategoryColors(container = Color(0xFF1A3152), content = Color(0xFFA4CAFE), dot = Color(0xFF60A5FA)),
    PocketUniCategoryColors(container = Color(0xFF472F10), content = Color(0xFFFCD34D), dot = Color(0xFFFBBF24)),
    PocketUniCategoryColors(container = Color(0xFF14383D), content = Color(0xFF7EDCE2), dot = Color(0xFF22D3EE)),
)

private const val DARK_SURFACE_LUMINANCE_THRESHOLD = 0.5f

/**
 * 为指定学分类别分配稳定且适配明暗主题的区分色标。
 * 优先按学校类别列表顺序索引，确保不同学分类别在活动广场、我的活动、详情和学分中心保持同色。
 */
@Composable
fun pocketUniCategoryColors(categoryName: String, categoryOrder: List<String> = emptyList()): PocketUniCategoryColors {
    val primaryName = categoryName.substringBefore(" · ").trim()
    val palette = if (MaterialTheme.colorScheme.surface.luminance() < DARK_SURFACE_LUMINANCE_THRESHOLD) {
        DARK_CATEGORY_PALETTE
    } else {
        LIGHT_CATEGORY_PALETTE
    }
    val orderedIndex = categoryOrder.indexOfFirst { it.equals(primaryName, ignoreCase = true) }
    val slot = if (orderedIndex >= 0) {
        orderedIndex % palette.size
    } else {
        (primaryName.hashCode() and Int.MAX_VALUE) % palette.size
    }
    return palette[slot]
}

/** 渲染学分类别色标圆点，用于模块汇总卡片与列表徽章建立直观对应。 */
@Composable
fun PocketUniCategoryDot(categoryName: String, categoryOrder: List<String>, modifier: Modifier = Modifier) {
    val colors = pocketUniCategoryColors(categoryName = categoryName, categoryOrder = categoryOrder)
    Box(
        modifier = modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(colors.dot),
    )
}
