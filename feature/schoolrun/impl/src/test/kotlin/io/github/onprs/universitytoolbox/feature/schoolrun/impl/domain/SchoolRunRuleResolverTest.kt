package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunSettingsDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.UploadSunshineRunPayloadDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SchoolRunRuleResolverTest {

    @Test
    fun `resolveStartWindow handles cross-midnight and normal windows cleanly`() {
        assertEquals(360 to 1440, SchoolRunRuleResolver.resolveStartWindow(360, 30))
        assertEquals(360 to 1440, SchoolRunRuleResolver.resolveStartWindow(360, 0))
        assertEquals(390 to 1320, SchoolRunRuleResolver.resolveStartWindow(390, 1320))
        val (lo, hi) = SchoolRunRuleResolver.resolveStartWindow(360, 30)
        assertTrue(hi - lo > 600)
    }

    @Test
    fun `resolveRules picks gender specific bounds and resolves safe pace range`() {
        val femaleSettings = SchoolRunSettingsDto(
            gender = "1",
            paceMinMale = 3.0,
            paceMaxMale = 8.5,
            paceMinFemale = 3.5,
            paceMaxFemale = 9.5,
            totalDistanceMale = 2000.0,
            totalDistanceFemale = 1600.0,
            timeStart = "06:00",
            timeEnd = "00:30",
        )
        val rules = SchoolRunRuleResolver.resolveRules(femaleSettings)
        assertEquals(1600.0, rules.distanceMeters, 1e-6)
        assertEquals(3.5, rules.paceMin, 1e-6)
        assertEquals(9.5, rules.paceMax, 1e-6)
        assertTrue(rules.isCrossMidnightWindow)
        assertEquals(360, rules.effectiveWindowStartMinute)
        assertEquals(1440, rules.effectiveWindowEndMinute)

        val (lo, hi) = SchoolRunRuleResolver.resolveSafePaceRange(
            rules = rules,
            centerPace = 3.4,
            paceBand = 0.6,
        )
        assertEquals(3.6, lo, 1e-6)
        assertEquals(4.0, hi, 1e-6)
    }

    @Test
    fun `compareSentAndStored detects silent server mutations without false positive on invalidReason`() {
        val sent = UploadSunshineRunPayloadDto(
            startTime = 1000L,
            endTime = 693_000L,
            totalDistance = 2060.0,
            totalDuration = 692_000L,
            avgPace = 5.6,
            calories = 133,
            checkPointsCount = 3,
            totalCheckPoints = 3,
            pathPoints = emptyList(),
            valid = true,
            invalidReason = null,
        )
        val matchingStored = SunshineRunRecordDto(
            id = "rec-1",
            startTime = 1000L,
            endTime = 693_000L,
            totalDistance = 2060.0,
            totalDuration = 692_000L,
            avgPace = 5.6,
            calories = 133,
            checkPointsCount = 3,
            totalCheckPoints = 3,
            valid = true,
            invalidReason = null,
        )
        assertFalse(SchoolRunRuleResolver.compareSentAndStored(sent, matchingStored).hasWarning)
        assertTrue(SchoolRunRuleResolver.compareSentAndStored(sent, null).missingFromServer)

        val mutatedDist = SchoolRunRuleResolver.compareSentAndStored(
            sent,
            matchingStored.copy(totalDistance = 10.0),
        )
        assertTrue(mutatedDist.hasWarning)
        assertTrue(mutatedDist.mismatchedFields.any { it.contains("距离") })

        val silentInvalid = SchoolRunRuleResolver.compareSentAndStored(
            sent,
            matchingStored.copy(valid = false, invalidReason = null),
        )
        assertTrue(silentInvalid.hasWarning)

        val reasonedInvalid = SchoolRunRuleResolver.compareSentAndStored(
            sent,
            matchingStored.copy(valid = false, invalidReason = "今日已有有效成绩"),
        )
        assertFalse(reasonedInvalid.hasWarning)
    }

    @Test
    fun `extractFingerprintGroups identifies largest identical signature batch`() {
        val records = listOf(
            SunshineRunRecordDto(
                id = "a1",
                startTime = 100,
                totalDistance = 2060.04,
                avgPace = 5.601,
                totalDuration = 692_000,
            ),
            SunshineRunRecordDto(
                id = "a2",
                startTime = 200,
                totalDistance = 2060.02,
                avgPace = 5.604,
                totalDuration = 692_000,
            ),
            SunshineRunRecordDto(
                id = "a3",
                startTime = 300,
                totalDistance = 2060.01,
                avgPace = 5.600,
                totalDuration = 692_000,
            ),
            SunshineRunRecordDto(
                id = "b1",
                startTime = 400,
                totalDistance = 2120.5,
                avgPace = 5.20,
                totalDuration = 661_000,
            ),
        )
        val groups = SchoolRunRuleResolver.extractFingerprintGroups(records)
        assertEquals(2, groups.size)
        assertEquals(3, groups.first().records.size)
        assertEquals(listOf("a3", "a2", "a1"), groups.first().records.map { it.id })
    }
}
