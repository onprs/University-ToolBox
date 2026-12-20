package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 轨迹仿真结果：保证总距离、总时长、平均配速与点序列严格自洽。
 */
data class SimulatedTrack(
    val points: List<LatLngPointDto>,
    val totalDistanceMeters: Double,
    val durationSeconds: Double,
    val avgPaceMinPerKm: Double,
    val estimatedCalories: Int,
)

/**
 * 逼真 1 Hz 跑步轨迹仿真器（移植自 School-Run `try_upload.py`）：
 * - 使用闭合 Catmull-Rom 样条圆滑连接全部打卡点并按弧长重采样；
 * - 注入慢速配速漂移 + 中速呼吸步频起伏（AR(1) 一阶自回归过程）；
 * - 打卡点附近自然停顿（每次 2~6 秒低速步进）；
 * - 叠加相关 GPS 慢漂移与抖动噪声；
 * - 两轮距离闭环校准使实际轨迹连线长度落在目标距离 ±0.5% 内，并反推自洽平均配速。
 */
object TrackSimulator {
    const val DEFAULT_NOISE_METERS = 1.4
    private const val METERS_PER_DEG_LAT = 111320.0
    private const val SPLINE_STEP_METERS = 1.0
    private const val DENSE_SAMPLE_STEP_METERS = 0.25
    private const val MIN_SEGMENT_STEPS = 12
    private const val MIN_POINT_COUNT = 10
    private const val DWELL_RESERVE_FACTOR = 0.97
    private const val SLOW_PACE_PHI = 0.985
    private const val SLOW_PACE_SIGMA = 0.05
    private const val MID_PACE_PHI = 0.86
    private const val MID_PACE_SIGMA = 0.06
    private const val DRIFT_PHI = 0.97
    private const val DRIFT_SIGMA_RATIO = 0.7
    private const val JITTER_PHI = 0.8
    private const val JITTER_SIGMA_RATIO = 0.45
    private const val MIN_DWELL_SECONDS = 2
    private const val MAX_DWELL_SECONDS_EXCLUSIVE = 7
    private const val DWELL_STEP_METERS = 0.15
    private const val MIN_SPEED_SCALE = 0.35
    private const val CHECKPOINT_DWELL_TRIGGER_METERS = 6.0
    private const val CALIBRATION_ROUNDS = 2
    private const val DISTANCE_TOLERANCE_RATIO = 0.005
    private const val MIN_SAFE_DIVISOR = 1e-6
    private const val COORD_SCALE = 1_000_000.0
    private const val FALLBACK_RING_RADIUS_METERS = 60.0
    private const val FALLBACK_PAIR_OFFSET_RATIO = 0.35
    private const val SECONDS_PER_MINUTE = 60.0
    private const val METERS_PER_KM = 1000.0
    private const val DEFAULT_CALORIES_PER_KM = 65.0
    private const val MIN_RANDOM_CALORIES_PER_KM = 60.0
    private const val MAX_RANDOM_CALORIES_PER_KM = 70.0
    private const val HALF = 0.5
    private const val TWO = 2.0
    private const val THREE = 3.0
    private const val FOUR = 4.0
    private const val FIVE = 5.0
    private const val MIN_UNIFORM = 1e-12

    private data class ResampledLoop(val points: List<LatLngPointDto>, val arcs: DoubleArray, val totalLength: Double)

    private data class WalkContext(
        val loop: ResampledLoop,
        val checkpointArcs: DoubleArray,
        val pointCount: Int,
        val baseStepMeters: Double,
        val slowPace: DoubleArray,
        val midPace: DoubleArray,
        val driftLat: DoubleArray,
        val driftLng: DoubleArray,
        val jitterLat: DoubleArray,
        val jitterLng: DoubleArray,
        val dwellPlan: IntArray,
    )

    private data class WalkResult(val points: List<LatLngPointDto>, val totalMeters: Double)

    /** 平面投影近似两点距离（米）。 */
    fun meters(a: LatLngPointDto, b: LatLngPointDto): Double {
        val dy = (b.latitude - a.latitude) * METERS_PER_DEG_LAT
        val dx = (b.longitude - a.longitude) * METERS_PER_DEG_LAT * cos(Math.toRadians(a.latitude))
        return hypot(dx, dy)
    }

    /**
     * 生成一条 1 Hz 模拟跑步轨迹，保证上报距离、时长与配速完全自洽。
     */
    fun buildTrack(
        checkpoints: List<LatLngPointDto>,
        targetMeters: Double,
        durationSeconds: Double,
        random: Random = Random.Default,
        noiseMeters: Double = DEFAULT_NOISE_METERS,
        randomizeCalories: Boolean = true,
    ): SimulatedTrack {
        require(checkpoints.isNotEmpty()) { "至少需要 1 个打卡点坐标" }
        val normalizedCheckpoints = ensureRingCheckpoints(checkpoints)
        val loop = buildClosedLoop(normalizedCheckpoints, SPLINE_STEP_METERS)
        val pointCount = max(MIN_POINT_COUNT, durationSeconds.roundToInt())
        val safeNoise = noiseMeters.coerceAtLeast(0.0)
        var baseStep = targetMeters / max(1.0, pointCount * DWELL_RESERVE_FACTOR)

        val slow = ar1Series(random, SLOW_PACE_PHI, SLOW_PACE_SIGMA, pointCount)
        val mid = ar1Series(random, MID_PACE_PHI, MID_PACE_SIGMA, pointCount)
        val driftLat = ar1Series(random, DRIFT_PHI, safeNoise * DRIFT_SIGMA_RATIO, pointCount)
        val driftLng = ar1Series(random, DRIFT_PHI, safeNoise * DRIFT_SIGMA_RATIO, pointCount)
        val jitterLat = ar1Series(random, JITTER_PHI, safeNoise * JITTER_SIGMA_RATIO, pointCount)
        val jitterLng = ar1Series(random, JITTER_PHI, safeNoise * JITTER_SIGMA_RATIO, pointCount)
        val dwellPlan = IntArray(max(8, checkpoints.size * 4)) {
            random.nextInt(MIN_DWELL_SECONDS, MAX_DWELL_SECONDS_EXCLUSIVE)
        }
        val checkpointArcs = DoubleArray(checkpoints.size) { cpIndex ->
            val cp = checkpoints[cpIndex]
            var bestIdx = 0
            var bestDist = Double.MAX_VALUE
            for (idx in loop.points.indices) {
                val dist = meters(loop.points[idx], cp)
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = idx
                }
            }
            loop.arcs[bestIdx]
        }

        var context = WalkContext(
            loop = loop,
            checkpointArcs = checkpointArcs,
            pointCount = pointCount,
            baseStepMeters = baseStep,
            slowPace = slow,
            midPace = mid,
            driftLat = driftLat,
            driftLng = driftLng,
            jitterLat = jitterLat,
            jitterLng = jitterLng,
            dwellPlan = dwellPlan,
        )

        var walked = walkLoop(context)
        repeat(CALIBRATION_ROUNDS) {
            val delta = abs(walked.totalMeters - targetMeters)
            if (targetMeters > 0.0 && delta > targetMeters * DISTANCE_TOLERANCE_RATIO) {
                baseStep *= targetMeters / max(walked.totalMeters, MIN_SAFE_DIVISOR)
                context = context.copy(baseStepMeters = baseStep)
                walked = walkLoop(context)
            }
        }

        val totalMeters = roundToScale(walked.totalMeters, 1000.0)
        val avgPace = if (totalMeters > 0.0) {
            roundToScale((durationSeconds / SECONDS_PER_MINUTE) / (totalMeters / METERS_PER_KM), 1000.0)
        } else {
            0.0
        }
        val calFactor = if (randomizeCalories) {
            MIN_RANDOM_CALORIES_PER_KM +
                random.nextDouble() * (MAX_RANDOM_CALORIES_PER_KM - MIN_RANDOM_CALORIES_PER_KM)
        } else {
            DEFAULT_CALORIES_PER_KM
        }
        val calories = (totalMeters / METERS_PER_KM * calFactor).toInt().coerceAtLeast(1)
        return SimulatedTrack(
            points = walked.points,
            totalDistanceMeters = totalMeters,
            durationSeconds = durationSeconds,
            avgPaceMinPerKm = avgPace,
            estimatedCalories = calories,
        )
    }

    private fun ensureRingCheckpoints(cps: List<LatLngPointDto>): List<LatLngPointDto> = when (cps.size) {
        1 -> {
            val c = cps[0]
            val dLat = FALLBACK_RING_RADIUS_METERS / METERS_PER_DEG_LAT
            val dLng = FALLBACK_RING_RADIUS_METERS / (METERS_PER_DEG_LAT * cos(Math.toRadians(c.latitude)))
            listOf(
                c,
                LatLngPointDto(c.latitude + dLat, c.longitude),
                LatLngPointDto(c.latitude + dLat, c.longitude + dLng),
                LatLngPointDto(c.latitude, c.longitude + dLng),
            )
        }

        2 -> {
            val a = cps[0]
            val b = cps[1]
            val midLat = (a.latitude + b.latitude) * HALF
            val midLng = (a.longitude + b.longitude) * HALF
            val dLat = (b.longitude - a.longitude) * FALLBACK_PAIR_OFFSET_RATIO
            val dLng = -(b.latitude - a.latitude) * FALLBACK_PAIR_OFFSET_RATIO
            listOf(
                a,
                LatLngPointDto(midLat + dLat, midLng + dLng),
                b,
                LatLngPointDto(midLat - dLat, midLng - dLng),
            )
        }

        else -> cps
    }

    private fun catmullRom(
        p0: LatLngPointDto,
        p1: LatLngPointDto,
        p2: LatLngPointDto,
        p3: LatLngPointDto,
        t: Double,
    ): LatLngPointDto {
        val t2 = t * t
        val t3 = t2 * t
        fun axis(a: Double, b: Double, c: Double, d: Double): Double = HALF * (
            TWO * b +
                (-a + c) * t +
                (TWO * a - FIVE * b + FOUR * c - d) * t2 +
                (-a + THREE * b - THREE * c + d) * t3
            )
        return LatLngPointDto(
            latitude = axis(p0.latitude, p1.latitude, p2.latitude, p3.latitude),
            longitude = axis(p0.longitude, p1.longitude, p2.longitude, p3.longitude),
        )
    }

    private fun buildClosedLoop(cps: List<LatLngPointDto>, stepMeters: Double): ResampledLoop {
        val n = cps.size
        val dense = ArrayList<LatLngPointDto>(n * MIN_SEGMENT_STEPS * 2)
        for (i in 0 until n) {
            val p0 = cps[(i - 1 + n) % n]
            val p1 = cps[i]
            val p2 = cps[(i + 1) % n]
            val p3 = cps[(i + 2) % n]
            val steps = max(MIN_SEGMENT_STEPS, (meters(p1, p2) / DENSE_SAMPLE_STEP_METERS).toInt())
            for (k in 0 until steps) {
                dense.add(catmullRom(p0, p1, p2, p3, k.toDouble() / steps))
            }
        }
        val cum = DoubleArray(dense.size + 1)
        for (i in dense.indices) {
            val next = dense[(i + 1) % dense.size]
            cum[i + 1] = cum[i] + meters(dense[i], next)
        }
        val total = cum.last()
        val loop = ArrayList<LatLngPointDto>((total / stepMeters).toInt().coerceAtLeast(1) + 2)
        val arcsList = ArrayList<Double>(loop.size + 16)
        var s = 0.0
        var j = 0
        while (s < total) {
            while (j + 2 < cum.size && cum[j + 1] < s) {
                j++
            }
            val seg = cum[j + 1] - cum[j]
            val f = if (seg <= 0.0) 0.0 else (s - cum[j]) / seg
            val a = dense[j]
            val b = dense[(j + 1) % dense.size]
            loop.add(
                LatLngPointDto(
                    latitude = a.latitude + (b.latitude - a.latitude) * f,
                    longitude = a.longitude + (b.longitude - a.longitude) * f,
                ),
            )
            arcsList.add(s)
            s += stepMeters
        }
        return ResampledLoop(
            points = loop,
            arcs = arcsList.toDoubleArray(),
            totalLength = max(total, 1.0),
        )
    }

    private fun pointAtArc(loop: ResampledLoop, arc: Double): LatLngPointDto {
        val rawIndex = loop.arcs.binarySearch(arc)
        val insertion = if (rawIndex >= 0) rawIndex else -rawIndex - 1
        if (insertion <= 0) return loop.points.first()
        if (insertion >= loop.points.size) return loop.points.last()
        val span = loop.arcs[insertion] - loop.arcs[insertion - 1]
        val f = if (span <= 0.0) 0.0 else (arc - loop.arcs[insertion - 1]) / span
        val a = loop.points[insertion - 1]
        val b = loop.points[insertion]
        return LatLngPointDto(
            latitude = a.latitude + (b.latitude - a.latitude) * f,
            longitude = a.longitude + (b.longitude - a.longitude) * f,
        )
    }

    private fun arcGap(a: Double, b: Double, total: Double): Double {
        val diff = abs(a - b) % total
        return min(diff, total - diff)
    }

    private fun ar1Series(random: Random, phi: Double, sigma: Double, n: Int): DoubleArray {
        val out = DoubleArray(n)
        var x = 0.0
        val scale = sqrt(1.0 - phi * phi) * sigma
        for (i in 0 until n) {
            x = phi * x + nextGaussian(random) * scale
            out[i] = x
        }
        return out
    }

    private fun nextGaussian(random: Random): Double {
        val u1 = max(random.nextDouble(), MIN_UNIFORM)
        val u2 = random.nextDouble()
        return sqrt(-TWO * ln(u1)) * cos(TWO * PI * u2)
    }

    private fun walkLoop(ctx: WalkContext): WalkResult {
        val pts = ArrayList<LatLngPointDto>(ctx.pointCount)
        val dwelt = HashSet<Long>()
        var dwellLeft = 0
        var planIndex = 0
        var s = 0.0
        var total = 0.0
        var prev: LatLngPointDto? = null
        val loopLen = ctx.loop.totalLength

        for (i in 0 until ctx.pointCount) {
            val step = if (dwellLeft > 0) {
                dwellLeft--
                DWELL_STEP_METERS
            } else {
                ctx.baseStepMeters * max(MIN_SPEED_SCALE, 1.0 + ctx.slowPace[i] + ctx.midPace[i])
            }
            s += step
            val arc = s % loopLen
            val basePt = pointAtArc(ctx.loop, arc)
            val lat = basePt.latitude + (ctx.driftLat[i] + ctx.jitterLat[i]) / METERS_PER_DEG_LAT
            val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(MIN_SAFE_DIVISOR)
            val lng = basePt.longitude + (ctx.driftLng[i] + ctx.jitterLng[i]) / (METERS_PER_DEG_LAT * cosLat)
            val rounded = LatLngPointDto(
                latitude = roundToScale(lat, COORD_SCALE),
                longitude = roundToScale(lng, COORD_SCALE),
            )
            if (prev != null) {
                total += meters(prev, rounded)
            }
            pts.add(rounded)
            prev = rounded

            val lap = (s / loopLen).toLong()
            for (k in ctx.checkpointArcs.indices) {
                val key = (lap shl 16) or k.toLong()
                if (key !in dwelt && arcGap(arc, ctx.checkpointArcs[k], loopLen) < CHECKPOINT_DWELL_TRIGGER_METERS) {
                    dwelt.add(key)
                    dwellLeft = ctx.dwellPlan[planIndex % ctx.dwellPlan.size]
                    planIndex++
                    break
                }
            }
        }
        return WalkResult(points = pts, totalMeters = total)
    }

    private fun roundToScale(value: Double, scale: Double): Double = round(value * scale) / scale
}
