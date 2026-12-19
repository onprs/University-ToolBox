package io.github.onprs.universitytoolbox.feature.chaoxingstudy.api

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ChaoxingStudyNavKeyTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `all nav keys round-trip through kotlinx serialization cleanly`() {
        val keys: List<ChaoxingStudyNavKey> = listOf(
            ChaoxingStudyNavKey.StudyHub,
            ChaoxingStudyNavKey.CourseDetail(
                accountId = "acc-1",
                courseId = "1001",
                clazzId = "2002",
                cpi = "3003",
                courseName = "数据结构",
            ),
            ChaoxingStudyNavKey.PlanRunner(planId = "plan-1"),
            ChaoxingStudyNavKey.WorkReview(taskId = "task-1"),
            ChaoxingStudyNavKey.TikuModels,
            ChaoxingStudyNavKey.CacheAndUsage,
        )

        for (key in keys) {
            val encoded = json.encodeToString(ChaoxingStudyNavKey.serializer(), key)
            val decoded = json.decodeFromString(ChaoxingStudyNavKey.serializer(), encoded)
            assertEquals(key, decoded)
        }
    }
}
