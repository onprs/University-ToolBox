package io.github.onprs.universitytoolbox.feature.schoolrun.api

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class SchoolRunNavKeyTest {

    @Test
    fun `nav keys round trip cleanly with kotlinx serialization`() {
        val keys: List<SchoolRunNavKey> = listOf(
            SchoolRunNavKey.Home,
            SchoolRunNavKey.Accounts,
            SchoolRunNavKey.RecordDetail(accountId = "20250001@school@v1", recordId = "rec-123"),
        )
        keys.forEach { key ->
            val encoded = Json.encodeToString(SchoolRunNavKey.serializer(), key)
            val decoded = Json.decodeFromString(SchoolRunNavKey.serializer(), encoded)
            assertEquals(key, decoded)
        }
    }
}
