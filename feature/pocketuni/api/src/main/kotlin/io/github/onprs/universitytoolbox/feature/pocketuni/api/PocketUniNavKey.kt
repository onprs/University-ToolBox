package io.github.onprs.universitytoolbox.feature.pocketuni.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * 第二课堂（PocketUni）助手工具全局唯一标识，用于 ToolRegistry 注册、授权校验与远程熔断。
 */
const val POCKETUNI_TOOL_ID: String = "pocketuni"

/**
 * 第二课堂模块 Navigation 3 路由键集合。
 */
@Serializable
sealed interface PocketUniNavKey : NavKey {
    /** 第二课堂主工作台：账号切换、活动广场、我的活动、学分中心与自动抢活动。 */
    @Serializable
    data object Home : PocketUniNavKey

    /** 多账号与学校登录管理页。 */
    @Serializable
    data object Accounts : PocketUniNavKey

    /** 活动详情、报名材料填写、收藏、公告、成员与评价页。 */
    @Serializable
    data class ActivityDetail(val accountId: String, val activityId: Long, val activityTitle: String = "") :
        PocketUniNavKey

    /** 新建自动抢活动任务配置页。 */
    @Serializable
    data class GrabConfig(
        val accountId: String,
        val initialActivityId: Long? = null,
        val initialActivityTitle: String = "",
    ) : PocketUniNavKey
}
