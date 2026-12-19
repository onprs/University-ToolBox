package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 刷课与题库运行期配置快照。
 */
data class StudyRuntimeSettings(
    val globalConcurrency: Int = DEFAULT_GLOBAL_CONCURRENCY,
    val perAccountConcurrency: Int = DEFAULT_PER_ACCOUNT_CONCURRENCY,
    val tikuConcurrency: Int = DEFAULT_TIKU_CONCURRENCY,
    val requestIntervalMs: Long = DEFAULT_REQUEST_INTERVAL_MS,
    val defaultWorkSubmitMode: String = WorkSubmitMode.REVIEW,
    val secretFontDownloadUrl: String = DEFAULT_SECRETFONT_URL,
) {
    companion object {
        const val DEFAULT_GLOBAL_CONCURRENCY = 4
        const val DEFAULT_PER_ACCOUNT_CONCURRENCY = 2
        const val DEFAULT_TIKU_CONCURRENCY = 3
        const val DEFAULT_REQUEST_INTERVAL_MS = 40L
        const val MIN_CONCURRENCY = 1
        const val MAX_GLOBAL_CONCURRENCY = 16
        const val MAX_PER_ACCOUNT_CONCURRENCY = 6
        const val MAX_TIKU_CONCURRENCY = 8
        const val MIN_INTERVAL_MS = 20L
        const val MAX_INTERVAL_MS = 3000L

        const val DEFAULT_SECRETFONT_URL =
            "https://raw.githubusercontent.com/onprs/ByebyeOCS-Chaoxing/" +
                "d8393417a451d6bff96b6e0db5e40565e481d053/" +
                "internal/secretfont/secretfont_reference.bin.gz"
    }
}

@Singleton
class StudyPreferencesRepository @Inject constructor(private val dao: StudyPreferenceDao) {
    private val migrationMutex = Mutex()

    @Volatile
    private var migrated: Boolean = false

    val settings: Flow<StudyRuntimeSettings> = dao.observeAll()
        .onStart { ensureMigrated() }
        .map { rows ->
            val map = rows.associate { it.key to it.value }
            StudyRuntimeSettings(
                globalConcurrency = map[KEY_GLOBAL_CONCURRENCY]?.toIntOrNull()
                    ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_GLOBAL_CONCURRENCY)
                    ?: StudyRuntimeSettings.DEFAULT_GLOBAL_CONCURRENCY,
                perAccountConcurrency = map[KEY_ACCOUNT_CONCURRENCY]?.toIntOrNull()
                    ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_PER_ACCOUNT_CONCURRENCY)
                    ?: StudyRuntimeSettings.DEFAULT_PER_ACCOUNT_CONCURRENCY,
                tikuConcurrency = map[KEY_TIKU_CONCURRENCY]?.toIntOrNull()
                    ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_TIKU_CONCURRENCY)
                    ?: StudyRuntimeSettings.DEFAULT_TIKU_CONCURRENCY,
                requestIntervalMs = map[KEY_REQUEST_INTERVAL_MS]?.toLongOrNull()
                    ?.coerceIn(StudyRuntimeSettings.MIN_INTERVAL_MS, StudyRuntimeSettings.MAX_INTERVAL_MS)
                    ?: StudyRuntimeSettings.DEFAULT_REQUEST_INTERVAL_MS,
                defaultWorkSubmitMode = map[KEY_WORK_SUBMIT_MODE]
                    ?.takeIf { it == WorkSubmitMode.REVIEW || it == WorkSubmitMode.AUTO }
                    ?: WorkSubmitMode.REVIEW,
                secretFontDownloadUrl = map[KEY_SECRETFONT_URL]?.takeIf { it.isNotBlank() }
                    ?: StudyRuntimeSettings.DEFAULT_SECRETFONT_URL,
            )
        }

    suspend fun getCurrentSettings(): StudyRuntimeSettings {
        ensureMigrated()
        return StudyRuntimeSettings(
            globalConcurrency = dao.getValue(KEY_GLOBAL_CONCURRENCY)?.toIntOrNull()
                ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_GLOBAL_CONCURRENCY)
                ?: StudyRuntimeSettings.DEFAULT_GLOBAL_CONCURRENCY,
            perAccountConcurrency = dao.getValue(KEY_ACCOUNT_CONCURRENCY)?.toIntOrNull()
                ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_PER_ACCOUNT_CONCURRENCY)
                ?: StudyRuntimeSettings.DEFAULT_PER_ACCOUNT_CONCURRENCY,
            tikuConcurrency = dao.getValue(KEY_TIKU_CONCURRENCY)?.toIntOrNull()
                ?.coerceIn(StudyRuntimeSettings.MIN_CONCURRENCY, StudyRuntimeSettings.MAX_TIKU_CONCURRENCY)
                ?: StudyRuntimeSettings.DEFAULT_TIKU_CONCURRENCY,
            requestIntervalMs = dao.getValue(KEY_REQUEST_INTERVAL_MS)?.toLongOrNull()
                ?.coerceIn(StudyRuntimeSettings.MIN_INTERVAL_MS, StudyRuntimeSettings.MAX_INTERVAL_MS)
                ?: StudyRuntimeSettings.DEFAULT_REQUEST_INTERVAL_MS,
            defaultWorkSubmitMode = dao.getValue(KEY_WORK_SUBMIT_MODE)
                ?.takeIf { it == WorkSubmitMode.REVIEW || it == WorkSubmitMode.AUTO }
                ?: WorkSubmitMode.REVIEW,
            secretFontDownloadUrl = dao.getValue(KEY_SECRETFONT_URL)?.takeIf { it.isNotBlank() }
                ?: StudyRuntimeSettings.DEFAULT_SECRETFONT_URL,
        )
    }

    suspend fun updateSettings(updated: StudyRuntimeSettings) {
        ensureMigrated()
        val submitMode = if (updated.defaultWorkSubmitMode == WorkSubmitMode.AUTO) {
            WorkSubmitMode.AUTO
        } else {
            WorkSubmitMode.REVIEW
        }
        val entries = mutableListOf(
            StudyPreferenceEntity(KEY_SETTINGS_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION.toString()),
            StudyPreferenceEntity(
                KEY_GLOBAL_CONCURRENCY,
                updated.globalConcurrency.coerceIn(
                    StudyRuntimeSettings.MIN_CONCURRENCY,
                    StudyRuntimeSettings.MAX_GLOBAL_CONCURRENCY,
                ).toString(),
            ),
            StudyPreferenceEntity(
                KEY_ACCOUNT_CONCURRENCY,
                updated.perAccountConcurrency.coerceIn(
                    StudyRuntimeSettings.MIN_CONCURRENCY,
                    StudyRuntimeSettings.MAX_PER_ACCOUNT_CONCURRENCY,
                ).toString(),
            ),
            StudyPreferenceEntity(
                KEY_TIKU_CONCURRENCY,
                updated.tikuConcurrency.coerceIn(
                    StudyRuntimeSettings.MIN_CONCURRENCY,
                    StudyRuntimeSettings.MAX_TIKU_CONCURRENCY,
                ).toString(),
            ),
            StudyPreferenceEntity(
                KEY_REQUEST_INTERVAL_MS,
                updated.requestIntervalMs.coerceIn(
                    StudyRuntimeSettings.MIN_INTERVAL_MS,
                    StudyRuntimeSettings.MAX_INTERVAL_MS,
                ).toString(),
            ),
            StudyPreferenceEntity(KEY_WORK_SUBMIT_MODE, submitMode),
        )
        val trimmedUrl = updated.secretFontDownloadUrl.trim()
        if (trimmedUrl.isNotEmpty()) {
            entries.add(StudyPreferenceEntity(KEY_SECRETFONT_URL, trimmedUrl))
        }
        dao.putAll(entries)
    }

    private suspend fun ensureMigrated() {
        if (migrated) return
        migrationMutex.withLock {
            if (migrated) return
            val storedVersion = dao.getValue(KEY_SETTINGS_SCHEMA_VERSION)?.toIntOrNull() ?: LEGACY_SCHEMA_VERSION
            if (storedVersion < CURRENT_SCHEMA_VERSION) {
                val updates = mutableListOf(
                    StudyPreferenceEntity(KEY_SETTINGS_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION.toString()),
                )
                if (dao.getValue(KEY_REQUEST_INTERVAL_MS)?.toLongOrNull() == LEGACY_DEFAULT_REQUEST_INTERVAL_MS) {
                    updates.add(
                        StudyPreferenceEntity(
                            KEY_REQUEST_INTERVAL_MS,
                            StudyRuntimeSettings.DEFAULT_REQUEST_INTERVAL_MS.toString(),
                        ),
                    )
                }
                if (dao.getValue(KEY_SECRETFONT_URL) == LEGACY_SECRETFONT_URL) {
                    updates.add(
                        StudyPreferenceEntity(KEY_SECRETFONT_URL, StudyRuntimeSettings.DEFAULT_SECRETFONT_URL),
                    )
                }
                dao.putAll(updates)
            }
            migrated = true
        }
    }

    companion object {
        private const val KEY_SETTINGS_SCHEMA_VERSION = "settings_schema_version"
        private const val KEY_GLOBAL_CONCURRENCY = "global_concurrency"
        private const val KEY_ACCOUNT_CONCURRENCY = "per_account_concurrency"
        private const val KEY_TIKU_CONCURRENCY = "tiku_concurrency"
        private const val KEY_REQUEST_INTERVAL_MS = "request_interval_ms"
        private const val KEY_WORK_SUBMIT_MODE = "default_work_submit_mode"
        private const val KEY_SECRETFONT_URL = "secretfont_download_url"
        private const val LEGACY_SCHEMA_VERSION = 1
        private const val CURRENT_SCHEMA_VERSION = 2
        private const val LEGACY_DEFAULT_REQUEST_INTERVAL_MS = 400L
        private const val LEGACY_SECRETFONT_URL =
            "https://raw.githubusercontent.com/onprs/ByebyeOCS-Chaoxing/" +
                "a72835bb7ee2ec660add61f9143b7eb538876397/" +
                "internal/secretfont/secretfont_reference.bin.gz"
    }
}
