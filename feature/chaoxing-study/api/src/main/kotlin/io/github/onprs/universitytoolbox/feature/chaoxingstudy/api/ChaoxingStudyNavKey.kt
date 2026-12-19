package io.github.onprs.universitytoolbox.feature.chaoxingstudy.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * 学习通课程学习（刷课与 AI 题库）工具全局唯一标识，用于 ToolRegistry 注册、授权校验与远程熔断。
 */
const val CHAOXING_STUDY_TOOL_ID: String = "chaoxing_study"

/**
 * 学习通课程学习模块 Navigation 3 路由键集合。
 */
@Serializable
sealed interface ChaoxingStudyNavKey : NavKey {
    /** 学习工作台：账号切换、运行中计划看板与课程列表。 */
    @Serializable
    data object StudyHub : ChaoxingStudyNavKey

    /** 指定课程的多级章节树、任务点列表与学习计划创建入口。 */
    @Serializable
    data class CourseDetail(
        val accountId: String,
        val courseId: String,
        val clazzId: String,
        val cpi: String,
        val courseName: String,
    ) : ChaoxingStudyNavKey

    /** 学习计划执行进度、实时任务流、异常处置与并发热调页。 */
    @Serializable
    data class PlanRunner(val planId: String) : ChaoxingStudyNavKey

    /** 章节测验审阅、单题清除缓存重查、人工微调与确认提交页。 */
    @Serializable
    data class WorkReview(val taskId: String) : ChaoxingStudyNavKey

    /** 多协议题库模型、三槽位分配与端点连通/功能测试页。 */
    @Serializable
    data object TikuModels : ChaoxingStudyNavKey

    /** 精确答案缓存管理、Token 用量看板、运行参数与字形参考库管理页。 */
    @Serializable
    data object CacheAndUsage : ChaoxingStudyNavKey
}
