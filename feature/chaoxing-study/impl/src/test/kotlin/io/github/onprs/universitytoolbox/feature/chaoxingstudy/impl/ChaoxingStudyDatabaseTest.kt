package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.ChaoxingStudyDatabase
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.StudyCourseSnapshotEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuAudioTranscriptionEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheAudioLinkEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuCacheEntryEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuModelEntity
import io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.data.local.TikuSlotRole
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    @Test
    fun `snapshotDao orders pending before unsynced, completed, zero-task, and closed while preserving sortOrder`() =
        runTest {
            val dao = db.snapshotDao()
            val base = StudyCourseSnapshotEntity(
                accountId = "acc-1",
                courseId = "100",
                clazzId = "cl1",
                cpi = "cp1",
                title = "课",
                teacher = "王老师",
                coverUrl = "",
                platformState = "active",
                platformModifiedAt = 0L,
                chaptersJson = "[]",
                totalTaskPoints = 0,
                passedTaskPoints = 0,
                syncedAtMs = 1_000L,
            )
            dao.upsertAll(
                listOf(
                    base.copy(courseId = "1", title = "A已结课", platformState = "closed", sortOrder = 0),
                    base.copy(
                        courseId = "2",
                        title = "B零任务点",
                        sortOrder = 1,
                        progressSyncedAtMs = 1_000L,
                    ),
                    base.copy(
                        courseId = "3",
                        title = "C已完成较新",
                        totalTaskPoints = 10,
                        passedTaskPoints = 10,
                        sortOrder = 2,
                        progressSyncedAtMs = 1_000L,
                    ),
                    base.copy(
                        courseId = "4",
                        title = "D已完成较旧",
                        totalTaskPoints = 10,
                        passedTaskPoints = 10,
                        sortOrder = 5,
                        progressSyncedAtMs = 1_000L,
                    ),
                    base.copy(courseId = "5", title = "E未同步进度", sortOrder = 3, progressSyncedAtMs = 0L),
                    base.copy(
                        courseId = "6",
                        title = "Z待完成较旧",
                        totalTaskPoints = 20,
                        passedTaskPoints = 10,
                        sortOrder = 8,
                        progressSyncedAtMs = 1_000L,
                    ),
                    base.copy(
                        courseId = "7",
                        title = "Y待完成较新",
                        totalTaskPoints = 20,
                        passedTaskPoints = 5,
                        sortOrder = 4,
                        progressSyncedAtMs = 1_000L,
                    ),
                ),
            )

            val orderedIds = dao.getByAccount("acc-1").map { it.courseId }
            assertEquals(listOf("7", "6", "5", "3", "4", "2", "1"), orderedIds)
        }

    @Test
    fun `migration 1 to 2 passes Room validation, adds sortOrder, and backfills progressSyncedAtMs`() = runTest {
        val dbName = "chaoxing_study_mig_test.db"
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
        seedV1DatabaseFromExportedSchema(context, dbName)

        val migratedDb = Room.databaseBuilder(context, ChaoxingStudyDatabase::class.java, dbName)
            .addMigrations(ChaoxingStudyDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        try {
            val ordered = migratedDb.snapshotDao().getByAccount("acc1")
            assertEquals(listOf("c_synced", "c_fresh"), ordered.map { it.courseId })
            val byId = ordered.associateBy { it.courseId }
            assertEquals(0, byId["c_fresh"]?.sortOrder)
            assertEquals(0L, byId["c_fresh"]?.progressSyncedAtMs)
            assertEquals(0, byId["c_synced"]?.sortOrder)
            assertEquals(9_000L, byId["c_synced"]?.progressSyncedAtMs)
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    private fun seedV1DatabaseFromExportedSchema(context: Context, dbName: String) {
        val schemaRelPath =
            "schemas/${ChaoxingStudyDatabase::class.java.name}/1.json"
        val schemaFile = listOf(
            File(schemaRelPath),
            File("feature/chaoxing-study/impl/$schemaRelPath"),
        ).first { it.isFile }
        val schemaRoot = Json.parseToJsonElement(schemaFile.readText()).jsonObject["database"]!!.jsonObject
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(
                    object : SupportSQLiteOpenHelper.Callback(1) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            applyExportedSchema(db, schemaRoot)
                            db.execSQL(
                                "INSERT INTO `study_course_snapshots` VALUES (" +
                                    "'acc1','c_synced','cl1','cp1','习概论','王老师','','active'," +
                                    "123,'[{\"id\":1}]',44,22,9000)",
                            )
                            db.execSQL(
                                "INSERT INTO `study_course_snapshots` VALUES " +
                                    "('acc1','c_fresh','cl2','cp1','新课','李老师','','active',0,'[]',0,0,9000)",
                            )
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    },
                )
                .build(),
        )
        helper.writableDatabase.close()
        helper.close()
    }

    private fun applyExportedSchema(db: SupportSQLiteDatabase, schemaDb: JsonObject) {
        for (entityEl in schemaDb["entities"]!!.jsonArray) {
            val entity = entityEl.jsonObject
            val tableName = entity["tableName"]!!.jsonPrimitive.content
            val createSql = entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", tableName)
            db.execSQL(createSql)
            entity["indices"]?.jsonArray?.forEach { indexEl ->
                val indexSql = indexEl.jsonObject["createSql"]!!.jsonPrimitive.content
                    .replace("\${TABLE_NAME}", tableName)
                db.execSQL(indexSql)
            }
        }
        schemaDb["setupQueries"]?.jsonArray?.forEach { queryEl ->
            db.execSQL(queryEl.jsonPrimitive.content)
        }
    }
}
