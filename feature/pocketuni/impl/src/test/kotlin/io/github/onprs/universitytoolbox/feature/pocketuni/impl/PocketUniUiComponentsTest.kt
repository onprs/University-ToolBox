package io.github.onprs.universitytoolbox.feature.pocketuni.impl

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.designsystem.theme.UniversityToolboxTheme
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterGroupDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuActivityFilterOptionDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.screen.PocketUniActivitiesTab
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.CATEGORY_FILTER_KEY
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.PocketUniHomeUiState
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel.SUB_CATEGORY_FILTER_KEY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class PocketUniUiComponentsTest {
    private val composeTestRule = createComposeRule()

    private val ensureActivityRegisteredRule = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val component = ComponentName(app.packageName, ComponentActivity::class.java.name)
                val shadowPm = Shadows.shadowOf(app.packageManager)
                val activityInfo = ActivityInfo().apply {
                    packageName = component.packageName
                    name = component.className
                    exported = true
                }
                shadowPm.addOrUpdateActivity(activityInfo)
                base.evaluate()
            }
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(ensureActivityRegisteredRule).around(composeTestRule)

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `activitiesTab standalone subCategoryId in more dialog echoes selection, survives category tap, and resets`() {
        val stateHolder = mutableStateOf(
            PocketUniHomeUiState(
                filterGroups = listOf(
                    PuActivityFilterGroupDto(
                        key = CATEGORY_FILTER_KEY,
                        name = "类别",
                        infoList = listOf(
                            PuActivityFilterOptionDto(id = 1L, name = "思想成长"),
                        ),
                    ),
                    PuActivityFilterGroupDto(
                        key = SUB_CATEGORY_FILTER_KEY,
                        name = "细分方向",
                        infoList = listOf(
                            PuActivityFilterOptionDto(id = 88L, name = "科创竞赛"),
                        ),
                    ),
                ),
            ),
        )

        composeTestRule.setContent {
            UniversityToolboxTheme {
                PocketUniActivitiesTab(
                    state = stateHolder.value,
                    onSearchChange = {},
                    onSearchSubmit = {},
                    onUpdateFilters = { status, sort, filters ->
                        stateHolder.value = stateHolder.value.copy(
                            statusFilter = status,
                            sortOption = sort,
                            selectedFilters = filters,
                        )
                    },
                    onLoadMore = {},
                    onOpenActivity = { _, _ -> },
                )
            }
        }

        val moreText = context.getString(R.string.pocketuni_filter_more)
        val moreCountOne = context.getString(R.string.pocketuni_filter_more_count, 1)
        val confirmText = context.getString(R.string.pocketuni_common_confirm)
        val resetText = context.getString(R.string.pocketuni_filter_reset)

        // 1) 打开「更多筛选」弹窗选中独立顶级 subCategoryId 并确认
        composeTestRule.onNodeWithText(moreText).performClick()
        composeTestRule.onNodeWithText("科创竞赛").assertIsNotSelected().performClick()
        composeTestRule.onNodeWithText(confirmText).performClick()
        assertEquals(mapOf(SUB_CATEGORY_FILTER_KEY to 88L), stateHolder.value.selectedFilters)

        // 2) 点击顶部一级分类芯片，不得误清独立顶级 subCategoryId
        composeTestRule.onNodeWithText("思想成长").performClick()
        assertEquals(
            mapOf(CATEGORY_FILTER_KEY to 1L, SUB_CATEGORY_FILTER_KEY to 88L),
            stateHolder.value.selectedFilters,
        )

        // 3) 再次打开「更多筛选」弹窗，应正确回显「科创竞赛」为已选中态，点击「重置」后彻底清除且保留一级分类
        composeTestRule.onNodeWithText(moreCountOne).performClick()
        composeTestRule.onNodeWithText("科创竞赛").assertIsSelected()
        composeTestRule.onNodeWithText(resetText).performClick()
        assertEquals(mapOf(CATEGORY_FILTER_KEY to 1L), stateHolder.value.selectedFilters)
        assertFalse(SUB_CATEGORY_FILTER_KEY in stateHolder.value.selectedFilters)
    }
}
