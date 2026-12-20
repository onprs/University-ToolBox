package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity

/**
 * 课程列表分层排序规则（优先级由高到低）：
 * 0. 未结课且有待完成任务点；
 * 1. 未结课且尚未同步过任务点进度；
 * 2. 未结课且全部任务点已完成；
 * 3. 未结课且已确认无任务点（0 个任务点）；
 * 4. 已结课（`platformState == "closed"`）。
 *
 * 同一分层内部严格保持超星平台原始课程顺序（`sortOrder ASC`），
 * 兜底按课程 ID 降序与标题升序排列，确保展示顺序稳定且可预测。
 */
object StudyCourseOrdering {
    const val STATE_CLOSED = "closed"

    private const val TIER_IN_PROGRESS = 0
    private const val TIER_PENDING_SYNC = 1
    private const val TIER_COMPLETED = 2
    private const val TIER_NO_TASKS = 3
    private const val TIER_CLOSED = 4

    fun hasSyncedProgress(course: StudyCourseSnapshotEntity, refreshedThisSession: Boolean = false): Boolean =
        refreshedThisSession ||
            course.progressSyncedAtMs > 0L ||
            course.totalTaskPoints > 0 ||
            course.platformModifiedAt > 0L ||
            (course.chaptersJson.isNotBlank() && course.chaptersJson != "[]")

    fun pendingTaskPointCount(course: StudyCourseSnapshotEntity): Int =
        (course.totalTaskPoints - course.passedTaskPoints).coerceAtLeast(0)

    fun isCompleted(course: StudyCourseSnapshotEntity): Boolean = course.platformState != STATE_CLOSED &&
        course.totalTaskPoints > 0 &&
        course.passedTaskPoints >= course.totalTaskPoints

    fun tierOf(course: StudyCourseSnapshotEntity, refreshedThisSession: Boolean = false): Int = when {
        course.platformState == STATE_CLOSED -> TIER_CLOSED
        course.totalTaskPoints > 0 && course.passedTaskPoints < course.totalTaskPoints -> TIER_IN_PROGRESS
        course.totalTaskPoints > 0 && course.passedTaskPoints >= course.totalTaskPoints -> TIER_COMPLETED
        hasSyncedProgress(course, refreshedThisSession) -> TIER_NO_TASKS
        else -> TIER_PENDING_SYNC
    }

    fun sortCourses(
        courses: List<StudyCourseSnapshotEntity>,
        isRefreshedThisSession: (StudyCourseSnapshotEntity) -> Boolean = { false },
    ): List<StudyCourseSnapshotEntity> = courses.sortedWith(
        compareBy<StudyCourseSnapshotEntity>(
            { tierOf(it, isRefreshedThisSession(it)) },
            { it.sortOrder },
            { -(it.courseId.toLongOrNull() ?: 0L) },
            { it.title },
            { it.courseId },
            { it.clazzId },
        ),
    )

    /** 清洗历史本地快照或异常数据中残留的 `"null"` / `"undefined"` 占位教师名。 */
    fun sanitizeTeacher(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.equals("null", ignoreCase = true) || trimmed.equals("undefined", ignoreCase = true)) {
            ""
        } else {
            trimmed
        }
    }
}
