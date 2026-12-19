package io.github.onprs.universitytoolbox.feature.pocketuni.api

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class PocketUniNavKeyTest {
    @Test
    fun `all PocketUniNavKey variants round-trip through kotlinx serialization`() {
        val keys: List<PocketUniNavKey> = listOf(
            PocketUniNavKey.Home,
            PocketUniNavKey.Accounts,
            PocketUniNavKey.ActivityDetail(accountId = "acc-1", activityId = 123456L, activityTitle = "学术讲座"),
            PocketUniNavKey.GrabConfig(accountId = "acc-1", initialActivityId = 99L, initialActivityTitle = "迎新晚会"),
            PocketUniNavKey.GrabConfig(accountId = "acc-2"),
        )
        for (key in keys) {
            val encoded = Json.encodeToString(PocketUniNavKey.serializer(), key)
            val decoded = Json.decodeFromString(PocketUniNavKey.serializer(), encoded)
            assertEquals(key, decoded)
        }
        assertEquals("pocketuni", POCKETUNI_TOOL_ID)
    }
}
