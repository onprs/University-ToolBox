package io.github.onprs.universitytoolbox.feature.schoolrun.api

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/**
 * 模拟校园跑模块全局唯一标识，用于 ToolRegistry 注册、授权校验与远程熔断。
 */
const val SCHOOLRUN_TOOL_ID: String = "schoolrun"

/**
 * 模拟校园跑模块 Navigation 3 路由键集合。
 */
@Serializable
sealed interface SchoolRunNavKey : NavKey {
    /** 模拟校园跑主工作台：概览与模拟上传、服务端跑步记录与本地账本回滚。 */
    @Serializable
    data object Home : SchoolRunNavKey

    /** 多账号与后端环境管理页。 */
    @Serializable
    data object Accounts : SchoolRunNavKey

    /** 单条服务端跑步记录详情页。 */
    @Serializable
    data class RecordDetail(val accountId: String, val recordId: String) : SchoolRunNavKey
}
