package io.github.onprs.universitytoolbox.feature.pocketuni.impl.ui.viewmodel

import io.github.onprs.universitytoolbox.feature.pocketuni.impl.R
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuJoinMaterialFieldDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMaterialAnswerDto
import io.github.onprs.universitytoolbox.feature.pocketuni.impl.data.engine.PuMaterialAttachmentDto
import java.net.URI

internal sealed interface PocketUniMaterialValidationResult {
    data class Valid(val answers: List<PuMaterialAnswerDto>) : PocketUniMaterialValidationResult

    data class Invalid(val message: PocketUniUiText) : PocketUniMaterialValidationResult
}

/**
 * 报名材料前置校验与答案构造器：统一校验必填文本与 http/https 附件链接，避免延迟到后台失败。
 */
internal object PocketUniMaterialValidator {
    fun validateAndBuildAnswers(
        fields: List<PuJoinMaterialFieldDto>,
        inputs: Map<Long, String>,
    ): PocketUniMaterialValidationResult {
        val answers = ArrayList<PuMaterialAnswerDto>(fields.size)
        for (field in fields) {
            val label = field.title.trim().ifEmpty { "#${field.id}" }
            val raw = inputs[field.id].orEmpty().trim()
            if (field.isAttachmentType) {
                val urls = parseAttachmentUrls(raw)
                if (urls.any { !isValidHttpUrl(it) }) {
                    return PocketUniMaterialValidationResult.Invalid(
                        PocketUniUiText.Resource(R.string.pocketuni_error_material_invalid_url, listOf(label)),
                    )
                }
                if (field.isRequired && urls.isEmpty()) {
                    return PocketUniMaterialValidationResult.Invalid(
                        PocketUniUiText.Resource(R.string.pocketuni_error_material_required, listOf(label)),
                    )
                }
                answers.add(
                    PuMaterialAnswerDto(
                        mid = field.id,
                        textVal = "",
                        attach = urls.map { PuMaterialAttachmentDto(url = it, id = "") },
                    ),
                )
            } else {
                if (field.isRequired && raw.isEmpty()) {
                    return PocketUniMaterialValidationResult.Invalid(
                        PocketUniUiText.Resource(R.string.pocketuni_error_material_required, listOf(label)),
                    )
                }
                answers.add(PuMaterialAnswerDto(mid = field.id, textVal = raw, attach = emptyList()))
            }
        }
        return PocketUniMaterialValidationResult.Valid(answers)
    }

    private fun parseAttachmentUrls(raw: String): List<String> = raw
        .split(',', '，', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    private fun isValidHttpUrl(url: String): Boolean {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = parsed.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !parsed.host.isNullOrBlank()
    }
}
