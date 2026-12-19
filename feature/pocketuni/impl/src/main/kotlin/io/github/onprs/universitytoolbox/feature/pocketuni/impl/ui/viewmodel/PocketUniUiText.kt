package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * 面向界面层的多语言文本抽象：静态系统提示绑定字符串资源，平台透传文本保留原始动态内容。
 */
sealed interface PocketUniUiText {
    data class Resource(@param:StringRes val resId: Int, val args: List<Any> = emptyList()) : PocketUniUiText

    data class Dynamic(val text: String) : PocketUniUiText

    fun resolve(context: Context): String = when (this) {
        is Dynamic -> text
        is Resource -> when (args.size) {
            0 -> context.getString(resId)
            1 -> context.getString(resId, args[0])
            2 -> context.getString(resId, args[0], args[1])
            else -> context.getString(resId, args[0], args[1], args[2])
        }
    }
}

@Composable
internal fun PocketUniUiText.asString(): String = when (this) {
    is PocketUniUiText.Dynamic -> text
    is PocketUniUiText.Resource -> when (args.size) {
        0 -> stringResource(resId)
        1 -> stringResource(resId, args[0])
        2 -> stringResource(resId, args[0], args[1])
        else -> stringResource(resId, args[0], args[1], args[2])
    }
}
