package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.viewmodel

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * 模拟校园跑模块统一界面文案抽象，支持资源 ID、带参格式化与直出服务端消息。
 */
sealed interface SchoolRunUiText {
    data class Plain(val text: String) : SchoolRunUiText

    data class Resource(@param:StringRes val resId: Int, val args: List<Any> = emptyList()) : SchoolRunUiText

    @Suppress("SpreadOperator")
    fun resolve(context: Context): String = when (this) {
        is Plain -> text
        is Resource -> if (args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *args.toTypedArray())
        }
    }
}

@Suppress("SpreadOperator")
@Composable
fun SchoolRunUiText.asString(): String = when (this) {
    is SchoolRunUiText.Plain -> text
    is SchoolRunUiText.Resource -> if (args.isEmpty()) {
        stringResource(resId)
    } else {
        stringResource(resId, *args.toTypedArray())
    }
}
