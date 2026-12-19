package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuAudioTranscriptionEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheAudioLinkEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChaoxingStudyDatabaseTest {

    private lateinit var db: ChaoxingStudyDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ChaoxingStudyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `invalidating exact cache entry atomically invalidates linked audio transcription`() = runTest {
        val nowMs = 1_750_000_000_000L
        val expiresMs = nowMs + 86_400_000L
        val cacheDao = db.tikuCacheDao()

        cacheDao.insertAudioTranscription(
            TikuAudioTranscriptionEntity(
                id = "aud-1",
                cacheKey = "audio_key_1",
                scope = "user",
                scopeKeyHash = "scope_hash_a",
                audioDigest = "digest_audio_1",
                modelId = "mdl-1",
                promptVersion = "p1",
                transcript = "听力原文",
                sourceRequestId = "req-1",
                expiresAtMs = expiresMs,
                createdAtMs = nowMs,
            ),
        )
        cacheDao.saveExactCacheWithAudioLinks(
            entry = TikuCacheEntryEntity(
                id = "cache-1",
                cacheKey = "exact_key_1",
                offeringId = "mdl-1",
                promptVersion = "p1",
                normVersion = "n1",
                scope = "user",
                scopeKeyHash = "scope_hash_a",
                questionTitle = "听音频选择",
                questionOptions = "A. 是\nB. 否",
                questionType = "single",
                imagesDigest = "",
                audiosDigest = "digest_audio_1",
                answer = "A",
                sourceRequestId = "req-1",
                expiresAtMs = expiresMs,
                createdAtMs = nowMs,
            ),
            links = listOf(
                TikuCacheAudioLinkEntity(
                    cacheEntryId = "cache-1",
                    audioDigest = "digest_audio_1",
                    scope = "user",
                    scopeKeyHash = "scope_hash_a",
                ),
            ),
        )

        assertNotNull(cacheDao.findActiveExact("exact_key_1", nowMs))
        assertNotNull(cacheDao.findActiveAudioTranscription("audio_key_1", nowMs))

        val invalidated = cacheDao.invalidateExactAndLinkedAudio("cache-1", nowMs + 100L, "user_requery")
        assertTrue(invalidated)
        assertNull(cacheDao.findActiveExact("exact_key_1", nowMs + 200L))
        assertNull(cacheDao.findActiveAudioTranscription("audio_key_1", nowMs + 200L))
        assertFalse(cacheDao.invalidateExactAndLinkedAudio("cache-1", nowMs + 300L, "again"))
    }

    @Test
    fun `setUniqueSlotRole keeps only one model assigned to default slot`() = runTest {
        val dao = db.tikuModelDao()
        val base = TikuModelEntity(
            modelId = "m1",
            displayName = "Model 1",
            protocol = "openai-chat",
            vendor = "openai",
            baseUrl = "https://api.example.com/v1",
            upstreamModel = "gpt-4o",
            encryptedApiKey = "enc",
            maskedApiKey = "sk-****1234",
            vision = true,
            audio = false,
            toolCall = false,
            reasoning = false,
            contextLength = 128_000,
            maxOutputTokens = 2048,
            allowLoopback = false,
            allowPrivateLan = false,
            disabled = false,
            slotRole = TikuSlotRole.DEFAULT,
            updatedAtMs = 1L,
        )
        dao.upsert(base)
        dao.upsert(base.copy(modelId = "m2", displayName = "Model 2", slotRole = TikuSlotRole.NONE))

        dao.setUniqueSlotRole("m2", TikuSlotRole.DEFAULT, updatedAtMs = 2L)

        assertEquals(TikuSlotRole.NONE, dao.getById("m1")?.slotRole)
        assertEquals(TikuSlotRole.DEFAULT, dao.getById("m2")?.slotRole)
    }
}
