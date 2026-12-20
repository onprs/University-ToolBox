package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.core.designsystem.theme.UniversityToolboxTheme
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxAttachment
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine.CxChapter
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyRuntimeSettings
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.WorkSubmitMode
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain.SecretFontAssetState
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.CourseDetailBody
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.RuntimeSettingsCard
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.screen.SecretFontCard
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.ui.viewmodel.CourseDetailUiState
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
class StudyUiComponentsTest {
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
    fun `secretFontCard hides download button while checking and after download completes`() {
        val stateHolder = mutableStateOf(
            SecretFontAssetState(isStatusReady = false, isDownloaded = false, isLoadedInMemory = false),
        )
        composeTestRule.setContent {
            UniversityToolboxTheme {
                SecretFontCard(
                    fontState = stateHolder.value,
                    onDownload = {},
                    onRelease = {},
                    onDelete = {},
                )
            }
        }

        val checkingText = context.getString(R.string.chaoxing_study_font_status_checking)
        val downloadText = context.getString(R.string.chaoxing_study_font_download)
        val releaseText = context.getString(R.string.chaoxing_study_font_release)
        val deleteText = context.getString(R.string.chaoxing_study_font_delete)

        composeTestRule.onNodeWithText(checkingText).assertIsDisplayed()
        composeTestRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeTestRule.onNodeWithText(deleteText).assertDoesNotExist()

        stateHolder.value = SecretFontAssetState(isStatusReady = true, isDownloaded = false, isLoadedInMemory = false)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(downloadText).assertIsDisplayed()
        composeTestRule.onNodeWithText(deleteText).assertDoesNotExist()

        stateHolder.value = SecretFontAssetState(isStatusReady = true, isDownloaded = true, isLoadedInMemory = true)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeTestRule.onNodeWithText(releaseText).assertIsDisplayed()
        composeTestRule.onNodeWithText(deleteText).assertIsDisplayed()

        stateHolder.value = SecretFontAssetState(isStatusReady = true, isDownloaded = true, isLoadedInMemory = false)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(downloadText).assertDoesNotExist()
        composeTestRule.onNodeWithText(releaseText).assertDoesNotExist()
        composeTestRule.onNodeWithText(deleteText).assertIsDisplayed()
    }

    @Test
    fun `courseDetailBody renders loading indicator, error message, and selectable chapters`() {
        val stateHolder = mutableStateOf(CourseDetailUiState(courseName = "高等数学", isDiscovering = true))
        composeTestRule.setContent {
            UniversityToolboxTheme {
                CourseDetailBody(
                    state = stateHolder.value,
                    modifier = Modifier.fillMaxSize(),
                    onDiscover = {},
                    onSelectAll = {},
                    onClearSelection = {},
                    onToggleChapter = {},
                    onToggleKind = {},
                    onSubmitModeChange = {},
                )
            }
        }

        val discoveringText = context.getString(R.string.chaoxing_study_course_discovering)
        composeTestRule.onNodeWithText(discoveringText).assertIsDisplayed()

        stateHolder.value = CourseDetailUiState(
            courseName = "高等数学",
            isDiscovering = false,
            discoverError = "网络连接异常",
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("网络连接异常").assertIsDisplayed()

        val singleChapter = listOf(
            CxChapter(
                chapterId = "ch1",
                number = "1.1",
                title = "极限概念",
                sortOrder = 1,
                attachments = listOf(
                    CxAttachment(
                        cardIndex = 0,
                        objectId = "o1",
                        taskPointId = "j1",
                        kind = "video",
                        title = "视频",
                        passed = false,
                    ),
                ),
            ),
        )
        stateHolder.value = CourseDetailUiState(
            courseName = "高等数学",
            isDiscovering = false,
            hasSyncedChapters = true,
            chapters = singleChapter,
            selectedChapterIds = setOf("ch1"),
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1.1 极限概念").assertIsDisplayed()
        composeTestRule.onNodeWithText(context.getString(R.string.chaoxing_study_course_chapter_pending, 1))
            .assertIsDisplayed()
        composeTestRule.onNode(isToggleable()).assertIsOn()
        assertFalse(stateHolder.value.isDiscovering)

        stateHolder.value = stateHolder.value.copy(selectedChapterIds = emptySet())
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun `courseDetailBody never shows completed badge when filtered kind hides unfinished tasks`() {
        val doneBadgeText = context.getString(R.string.chaoxing_study_course_chapter_done)
        composeTestRule.setContent {
            UniversityToolboxTheme {
                CourseDetailBody(
                    state = CourseDetailUiState(
                        courseName = "高等数学",
                        isDiscovering = false,
                        hasSyncedChapters = true,
                        enabledKinds = setOf("video"),
                        chapters = listOf(
                            CxChapter(
                                chapterId = "ch_mixed",
                                number = "1.2",
                                title = "未完成测验章节",
                                sortOrder = 2,
                                attachments = listOf(
                                    CxAttachment(0, "o1", "j1", "video", "视频", passed = true),
                                    CxAttachment(0, "o2", "j2", "quiz", "章节测验", passed = false),
                                ),
                            ),
                        ),
                    ),
                    modifier = Modifier.fillMaxSize(),
                    onDiscover = {},
                    onSelectAll = {},
                    onClearSelection = {},
                    onToggleChapter = {},
                    onToggleKind = {},
                    onSubmitModeChange = {},
                )
            }
        }
        composeTestRule.onNodeWithText("1.2 未完成测验章节").assertIsDisplayed()
        composeTestRule.onNodeWithText(doneBadgeText).assertDoesNotExist()
    }

    @Test
    fun `courseDetailBody displays overall progress cleanly even with very long teacher list`() {
        val longTeacher = "刘维慧 杜莹莹 于阳 孙二平 张进娟 宋红岩 张晓 张少梅 孟丽华 马寒露 李忠丽 贾正茂"
        val expectedProgress = context.getString(R.string.chaoxing_study_course_overall_progress, 1, 2, 50)
        composeTestRule.setContent {
            UniversityToolboxTheme {
                CourseDetailBody(
                    state = CourseDetailUiState(
                        courseName = "大学物理实验",
                        teacher = longTeacher,
                        isDiscovering = false,
                        hasSyncedChapters = true,
                        chapters = listOf(
                            CxChapter(
                                chapterId = "ch1",
                                number = "1.1",
                                title = "绪论",
                                sortOrder = 1,
                                attachments = listOf(
                                    CxAttachment(0, "o1", "j1", "video", "视频", passed = true),
                                    CxAttachment(0, "o2", "j2", "document", "课件", passed = false),
                                ),
                            ),
                        ),
                    ),
                    modifier = Modifier.fillMaxSize(),
                    onDiscover = {},
                    onSelectAll = {},
                    onClearSelection = {},
                    onToggleChapter = {},
                    onToggleKind = {},
                    onSubmitModeChange = {},
                )
            }
        }
        composeTestRule.onNodeWithText(expectedProgress).assertIsDisplayed()
        composeTestRule.onNodeWithText(longTeacher).assertIsDisplayed()
    }

    @Test
    fun `runtimeSettingsCard reset restores unsaved slider and mode even when persisted settings equal defaults`() {
        val defaults = StudyRuntimeSettings()
        var resetClicks = 0
        var savedSettings: StudyRuntimeSettings? = null
        composeTestRule.setContent {
            UniversityToolboxTheme {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    RuntimeSettingsCard(
                        settings = defaults,
                        onSave = { savedSettings = it },
                        onReset = { resetClicks++ },
                    )
                }
            }
        }

        val sliders = composeTestRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        sliders[0].performSemanticsAction(SemanticsActions.SetProgress) { it(8f) }
        sliders[3].performSemanticsAction(SemanticsActions.SetProgress) { it(500f) }
        val autoModeText = context.getString(R.string.chaoxing_study_mode_auto)
        val reviewModeText = context.getString(R.string.chaoxing_study_mode_review)
        val resetText = context.getString(R.string.chaoxing_study_reset_defaults)
        val saveText = context.getString(R.string.chaoxing_study_save)
        val globalPrefix = context.getString(R.string.chaoxing_study_settings_global_conc)
        val intervalPrefix = context.getString(R.string.chaoxing_study_settings_interval)

        composeTestRule.onNodeWithText(autoModeText).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("$globalPrefix: 8").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("$intervalPrefix: 500 ms").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(autoModeText).performScrollTo().assertIsSelected()

        composeTestRule.onNodeWithText(resetText).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, resetClicks)
        composeTestRule.onNodeWithText("$globalPrefix: ${defaults.globalConcurrency}")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("$intervalPrefix: ${defaults.requestIntervalMs} ms")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText(reviewModeText).performScrollTo().assertIsSelected()

        composeTestRule.onNodeWithText(saveText).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertEquals(defaults, savedSettings)
        assertEquals(WorkSubmitMode.REVIEW, savedSettings?.defaultWorkSubmitMode)
    }
}
