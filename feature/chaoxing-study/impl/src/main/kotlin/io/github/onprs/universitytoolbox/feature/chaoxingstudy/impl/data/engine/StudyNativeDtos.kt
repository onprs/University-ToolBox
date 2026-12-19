package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class CxEnvelope(
    @SerialName("schema_version")
    val schemaVersion: String = "v1",
    val ok: Boolean = false,
    val data: JsonElement? = null,
    val error: CxError? = null,
)

@Serializable
data class CxError(
    val code: String = "",
    @SerialName("class")
    val failureClass: String = "",
    @SerialName("message")
    val message: String = "",
    val retryable: Boolean = false,
    @SerialName("retry_after_ms")
    val retryAfterMs: Long = 0L,
    val details: Map<String, String> = emptyMap(),
)

@Serializable
data class CxHandleResult(val handle: Long = 0L)

@Serializable
data class CxCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val expires: Double = 0.0,
)

@Serializable
data class CxSession(
    val cookies: List<CxCookie>,
    @SerialName("user_agent")
    val userAgent: String = DEFAULT_DESKTOP_USER_AGENT,
    @SerialName("authorized_by_user")
    val authorizedByUser: Boolean = true,
) {
    companion object {
        const val DEFAULT_DESKTOP_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    }
}

@Serializable
data class CxCourse(
    @SerialName("course_id")
    val courseId: String,
    @SerialName("class_id")
    val classId: String,
    val cpi: String,
    val title: String = "",
    val teacher: String = "",
    val term: String = "",
    @SerialName("cover_url")
    val coverUrl: String = "",
    @SerialName("cover_known")
    val coverKnown: Boolean = false,
    @SerialName("platform_state")
    val platformState: String = "active",
)

@Serializable
data class CxCourseListResult(
    val courses: List<CxCourse> = emptyList(),
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxCourseRef(
    @SerialName("course_id")
    val courseId: String,
    @SerialName("class_id")
    val classId: String,
    val cpi: String,
    @SerialName("cycle_key")
    val cycleKey: String = "",
)

@Serializable
data class CxCourseStructureHint(
    @SerialName("modified_at")
    val modifiedAt: Long = 0L,
    val indexes: Map<String, List<Int>> = emptyMap(),
)

@Serializable
data class CxAttachment(
    @SerialName("card_index")
    val cardIndex: Int = 0,
    @SerialName("object_id")
    val objectId: String = "",
    @SerialName("task_point_id")
    val taskPointId: String = "",
    val kind: String = "other",
    val title: String = "",
    @SerialName("duration_seconds")
    val durationSeconds: Double = 0.0,
    @SerialName("played_seconds")
    val playedSeconds: Double = 0.0,
    val passed: Boolean = false,
    @SerialName("passed_known")
    val passedKnown: Boolean = false,
    @SerialName("sort_order")
    val sortOrder: Int = 0,
)

@Serializable
data class CxChapter(
    @SerialName("chapter_id")
    val chapterId: String = "",
    @SerialName("parent_chapter_id")
    val parentChapterId: String = "",
    val number: String = "",
    @SerialName("is_group")
    val isGroup: Boolean = false,
    val closed: Boolean = false,
    val title: String = "",
    @SerialName("sort_order")
    val sortOrder: Int = 0,
    @SerialName("card_indexes")
    val cardIndexes: List<Int> = emptyList(),
    val attachments: List<CxAttachment> = emptyList(),
)

@Serializable
data class CxCourseSnapshot(
    val course: CxCourseRef,
    val title: String = "",
    val teacher: String = "",
    val term: String = "",
    val adapter: String = "",
    val chapters: List<CxChapter> = emptyList(),
    @SerialName("skipped_attachments")
    val skippedAttachments: Int = 0,
    @SerialName("platform_modified_at")
    val platformModifiedAt: Long = 0L,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxTaskRef(
    @SerialName("card_index")
    val cardIndex: Int,
    val course: CxCourseRef,
    @SerialName("chapter_id")
    val chapterId: String,
    @SerialName("object_id")
    val objectId: String,
    @SerialName("task_point_id")
    val taskPointId: String = "",
)

@Serializable
data class CxTaskCheck(
    val status: String = "unknown",
    val passed: Boolean = false,
    val source: String = "",
    @SerialName("play_time_seconds")
    val playTimeSeconds: Double? = null,
    val note: String = "",
)

@Serializable
data class CxTaskCheckResult(
    val check: CxTaskCheck,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxObservation(
    val fraction: Double? = null,
    @SerialName("position_seconds")
    val positionSeconds: Double? = null,
    @SerialName("duration_seconds")
    val durationSeconds: Double? = null,
    val source: String = "",
    val note: String = "",
)

@Serializable
data class CxMediaStepResult(
    val passed: Boolean = false,
    val completed: Boolean = false,
    @SerialName("next_report_after_ms")
    val nextReportAfterMs: Long = 0L,
    val observation: CxObservation = CxObservation(),
    val plan: JsonElement? = null,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxDocumentExecuteResult(
    val completed: Boolean = false,
    val observation: CxObservation = CxObservation(),
    @SerialName("platform_completion")
    val platformCompletion: CxTaskCheck? = null,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxWorkOption(val label: String = "", val value: String = "", val text: String = "")

@Serializable
data class CxWorkImage(
    val id: String = "",
    @SerialName("mime_type")
    val mimeType: String = "",
    val base64: String = "",
)

@Serializable
data class CxWorkAudio(
    val id: String = "",
    @SerialName("mime_type")
    val mimeType: String = "",
    val base64: String = "",
)

@Serializable
data class CxWorkQuestion(
    val id: String,
    val type: String,
    val title: String,
    val options: List<CxWorkOption> = emptyList(),
    val blanks: Int = 0,
    val images: List<CxWorkImage> = emptyList(),
    val audios: List<CxWorkAudio> = emptyList(),
)

@Serializable
data class CxWorkSheet(
    val fingerprint: String = "",
    val questions: List<CxWorkQuestion> = emptyList(),
    val submitted: Boolean = false,
)

@Serializable
data class CxWorkReadResult(
    val sheet: CxWorkSheet,
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxWorkAnswer(
    @SerialName("question_id")
    val questionId: String,
    val values: List<String>,
)

@Serializable
data class CxWorkSubmission(
    val accepted: Boolean = false,
    @SerialName("already_submitted")
    val alreadySubmitted: Boolean = false,
)

@Serializable
data class CxWorkSubmitResult(
    val submission: CxWorkSubmission = CxWorkSubmission(),
    @SerialName("updated_session")
    val updatedSession: CxSession? = null,
)

@Serializable
data class CxSecretFontStatus(
    val embedded: Boolean = false,
    @SerialName("default_loaded")
    val defaultLoaded: Boolean = false,
    @SerialName("default_entry_count")
    val defaultEntryCount: Int = 0,
    @SerialName("default_byte_size")
    val defaultByteSize: Long = 0L,
    @SerialName("engine_loaded")
    val engineLoaded: Boolean = false,
)

@Serializable
data class CxPacingConfig(
    @SerialName("chapter_concurrency")
    val chapterConcurrency: Int = DEFAULT_CHAPTER_CONCURRENCY,
    @SerialName("request_interval_ms")
    val requestIntervalMs: Long = DEFAULT_REQUEST_INTERVAL_MS,
    @SerialName("request_interval_floor_ms")
    val requestIntervalFloorMs: Long = DEFAULT_REQUEST_INTERVAL_FLOOR_MS,
    @SerialName("request_burst")
    val requestBurst: Int = DEFAULT_REQUEST_BURST,
) {
    companion object {
        const val DEFAULT_CHAPTER_CONCURRENCY = 12
        const val DEFAULT_REQUEST_INTERVAL_MS = 40L
        const val DEFAULT_REQUEST_INTERVAL_FLOOR_MS = 13L
        const val DEFAULT_REQUEST_BURST = 4
    }
}

@Serializable
data class TikuEnvelopeRequest(
    @SerialName("api_version")
    val apiVersion: String = "v1",
    @SerialName("call_id")
    val callId: String = "",
    val method: String,
    @SerialName("timeout_ms")
    val timeoutMs: Long = 90_000L,
    val payload: JsonElement? = null,
)

@Serializable
data class TikuError(
    val code: String = "",
    val message: String = "",
    @SerialName("http_status")
    val httpStatus: Int = 500,
    val retryable: Boolean = false,
    val details: JsonElement? = null,
)

@Serializable
data class TikuEnvelopeResponse(
    @SerialName("api_version")
    val apiVersion: String = "v1",
    @SerialName("call_id")
    val callId: String = "",
    val ok: Boolean = false,
    val data: JsonElement? = null,
    val error: TikuError? = null,
)

@Serializable
data class TikuModelSpec(
    val id: String,
    @SerialName("display_name")
    val displayName: String = "",
    val protocol: String,
    val vendor: String = "",
    @SerialName("base_url")
    val baseUrl: String,
    @SerialName("api_key")
    val apiKey: String = "",
    val model: String,
    val vision: Boolean = false,
    val audio: Boolean = false,
    @SerialName("tool_call")
    val toolCall: Boolean = false,
    val reasoning: Boolean = false,
    val context: Int = 0,
    val disabled: Boolean = false,
    @SerialName("max_output_tokens")
    val maxOutputTokens: Int = 2048,
)

@Serializable
data class TikuQuestionInput(
    val title: String,
    val options: String = "",
    val type: String = "single",
    val images: List<String> = emptyList(),
    val audios: List<String> = emptyList(),
)

@Serializable
data class TikuBudget(
    @SerialName("max_output_tokens")
    val maxOutputTokens: Int = 1024,
)

@Serializable
data class TikuCachePolicy(val allow: Boolean = true, @SerialName("ttl_days") val ttlDays: Int = 7)

@Serializable
data class TikuAudioKey(
    val index: Int = 0,
    @SerialName("audio_digest")
    val audioDigest: String = "",
    @SerialName("cache_key")
    val cacheKey: String = "",
)

@Serializable
data class TikuPreparedQuestion(
    val type: String = "single",
    @SerialName("title_text")
    val titleText: String = "",
    @SerialName("canonical_options")
    val canonicalOptions: String = "",
    @SerialName("images_digest")
    val imagesDigest: String = "",
    @SerialName("audios_digest")
    val audiosDigest: String = "",
    @SerialName("audio_digests")
    val audioDigests: List<String> = emptyList(),
)

@Serializable
data class TikuCacheKeys(
    @SerialName("normalization_version")
    val normalizationVersion: String = "",
    @SerialName("prompt_version")
    val promptVersion: String = "",
    val scope: String = "user",
    @SerialName("scope_key_hash")
    val scopeKeyHash: String = "",
    @SerialName("exact_cache_key")
    val exactCacheKey: String = "",
    @SerialName("audio_transcription_keys")
    val audioTranscriptionKeys: List<TikuAudioKey> = emptyList(),
    val prepared: TikuPreparedQuestion = TikuPreparedQuestion(),
)

@Serializable
data class TikuCall(
    val slot: String = "",
    @SerialName("model_id")
    val modelId: String = "",
    @SerialName("input_tokens")
    val inputTokens: Long? = null,
    @SerialName("output_tokens")
    val outputTokens: Long? = null,
    @SerialName("total_tokens")
    val totalTokens: Long? = null,
    @SerialName("cache_read_tokens")
    val cacheReadTokens: Long? = null,
    @SerialName("cache_write_tokens")
    val cacheWriteTokens: Long? = null,
    @SerialName("usage_complete")
    val usageComplete: Boolean = false,
    val status: String = "",
    @SerialName("latency_ms")
    val latencyMs: Long = 0L,
    @SerialName("error_code")
    val errorCode: String = "",
)

@Serializable
data class TikuUsage(
    @SerialName("input_tokens")
    val inputTokens: Long? = null,
    @SerialName("output_tokens")
    val outputTokens: Long? = null,
    @SerialName("total_tokens")
    val totalTokens: Long? = null,
    @SerialName("cache_read_tokens")
    val cacheReadTokens: Long? = null,
    @SerialName("cache_write_tokens")
    val cacheWriteTokens: Long? = null,
    val complete: Boolean = false,
    val calls: List<TikuCall> = emptyList(),
)

@Serializable
data class TikuTranscriptResult(
    val index: Int = 0,
    @SerialName("audio_digest")
    val audioDigest: String = "",
    @SerialName("cache_key")
    val cacheKey: String = "",
    @SerialName("model_id")
    val modelId: String = "",
    @SerialName("prompt_version")
    val promptVersion: String = "",
    val transcript: String = "",
    val cacheable: Boolean = false,
)

@Serializable
data class TikuSolveResponse(
    @SerialName("request_id")
    val requestId: String = "",
    val status: String = "",
    val question: String = "",
    val answer: String = "",
    val usage: TikuUsage = TikuUsage(),
    val cacheable: Boolean = false,
    @SerialName("cache_keys")
    val cacheKeys: TikuCacheKeys? = null,
    @SerialName("new_transcripts")
    val newTranscripts: List<TikuTranscriptResult> = emptyList(),
    @SerialName("latency_ms")
    val latencyMs: Long = 0L,
)

@Serializable
data class TikuDiscoveredModel(
    val id: String,
    @SerialName("display_name")
    val displayName: String = "",
    @SerialName("owned_by")
    val ownedBy: String = "",
    val capabilities: List<String> = emptyList(),
    val context: Int = 0,
    @SerialName("metadata_matched")
    val metadataMatched: Boolean = false,
)

@Serializable
data class TikuTestResult(
    val kind: String = "",
    val status: String = "",
    val reachable: Boolean = false,
    val functional: Boolean = false,
    @SerialName("latency_ms")
    val latencyMs: Long = 0L,
    @SerialName("error_code")
    val errorCode: String = "",
    val usage: TikuUsage? = null,
)
