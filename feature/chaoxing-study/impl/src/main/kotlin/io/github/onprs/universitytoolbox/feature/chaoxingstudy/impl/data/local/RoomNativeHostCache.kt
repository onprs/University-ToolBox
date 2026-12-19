package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local

import io.github.onprs.universitytoolbox.core.byebyeocsnative.NativeHostCache
import io.github.onprs.universitytoolbox.core.common.time.TimeProvider
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class NativeCardCacheEntryWire(
    val key: String = "",
    val indexes: List<Int> = emptyList(),
    @SerialName("expires_at")
    val expiresAt: String = "",
)

/**
 * 将 Go 学习通内核的跨账号章节卡片页码目录缓存落盘至 Room [StudyCardCacheDao]。
 */
@Singleton
class RoomNativeHostCache @Inject constructor(
    private val dao: StudyCardCacheDao,
    private val json: Json,
    private val timeProvider: TimeProvider,
) : NativeHostCache {

    override fun load(key: String): ByteArray? {
        val entity = runCatching { dao.getBlocking(key) }.getOrNull() ?: return null
        if (entity.expiresAtMs <= timeProvider.currentTimeMillis()) {
            return null
        }
        return entity.entryJson.toByteArray(Charsets.UTF_8)
    }

    override fun store(key: String, entryJson: ByteArray) {
        val raw = entryJson.toString(Charsets.UTF_8)
        val parsedExpiresMs = runCatching {
            val wire = json.decodeFromString<NativeCardCacheEntryWire>(raw)
            if (wire.expiresAt.isNotBlank()) Instant.parse(wire.expiresAt).toEpochMilli() else 0L
        }.getOrDefault(0L)
        val expiresAtMs = if (parsedExpiresMs > 0L) {
            parsedExpiresMs
        } else {
            timeProvider.currentTimeMillis() + DEFAULT_TTL_MS
        }
        runCatching {
            dao.upsertBlocking(
                StudyCardLayoutCacheEntity(
                    cacheKey = key,
                    entryJson = raw,
                    expiresAtMs = expiresAtMs,
                ),
            )
        }
    }

    companion object {
        private const val DEFAULT_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
