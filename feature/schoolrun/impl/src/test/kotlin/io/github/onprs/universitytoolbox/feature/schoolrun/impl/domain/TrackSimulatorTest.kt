package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSimulatorTest {

    private val squareCheckpoints = listOf(
        LatLngPointDto(30.0000, 120.0000),
        LatLngPointDto(30.0010, 120.0000),
        LatLngPointDto(30.0010, 120.0014),
        LatLngPointDto(30.0000, 120.0014),
    )

    @Test
    fun `buildTrack matches realistic 1Hz sampling distance pace dwell and uniqueness`() {
        val targetMeters = 2060.0
        val durationSeconds = 692.0
        val track = TrackSimulator.buildTrack(
            checkpoints = squareCheckpoints,
            targetMeters = targetMeters,
            durationSeconds = durationSeconds,
            random = Random(7L),
        )

        assertTrue("点数应接近时长秒数", abs(track.points.size - 692) <= 1)
        assertTrue(
            "实际连线距离 ${track.totalDistanceMeters} 应落在目标 ±2% 内",
            abs(track.totalDistanceMeters - targetMeters) <= targetMeters * 0.02,
        )

        val steps = track.points.zipWithNext { a, b -> TrackSimulator.meters(a, b) }
        val avgStep = track.totalDistanceMeters / track.points.size
        assertTrue("平均每秒步幅应符合跑步速度（实际 $avgStep）", avgStep in 2.0..4.0)
        assertTrue("打卡点附近应有低速停顿点", steps.any { it < 0.5 })
        assertTrue(
            "轨迹坐标不应大量重复",
            track.points.toSet().size > (track.points.size * 0.99).toInt(),
        )

        val expectedPace = (durationSeconds / 60.0) / (track.totalDistanceMeters / 1000.0)
        assertEquals(expectedPace, track.avgPaceMinPerKm, 0.002)
    }

    @Test
    fun `buildTrack is deterministic under fixed seed and handles single or dual checkpoints`() {
        val first = TrackSimulator.buildTrack(
            checkpoints = squareCheckpoints,
            targetMeters = 1600.0,
            durationSeconds = 540.0,
            random = Random(42L),
        )
        val second = TrackSimulator.buildTrack(
            checkpoints = squareCheckpoints,
            targetMeters = 1600.0,
            durationSeconds = 540.0,
            random = Random(42L),
        )
        assertEquals(first.points, second.points)
        assertEquals(first.totalDistanceMeters, second.totalDistanceMeters, 1e-6)

        val singleCp = TrackSimulator.buildTrack(
            checkpoints = listOf(LatLngPointDto(36.0005, 120.1234)),
            targetMeters = 1200.0,
            durationSeconds = 400.0,
            random = Random(3L),
        )
        assertEquals(400, singleCp.points.size)
        assertTrue(abs(singleCp.totalDistanceMeters - 1200.0) <= 30.0)

        val twoCps = TrackSimulator.buildTrack(
            checkpoints = listOf(
                LatLngPointDto(36.0000, 120.1200),
                LatLngPointDto(36.0012, 120.1215),
            ),
            targetMeters = 1500.0,
            durationSeconds = 500.0,
            random = Random(5L),
        )
        assertEquals(500, twoCps.points.size)
        assertTrue(abs(twoCps.totalDistanceMeters - 1500.0) <= 35.0)
    }
}
