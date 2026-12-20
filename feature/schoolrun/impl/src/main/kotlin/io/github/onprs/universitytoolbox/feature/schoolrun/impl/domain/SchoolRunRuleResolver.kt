package io.github.onprs.universitytoolbox.feature.schoolrun.impl.domain

import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunSettingsDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SunshineRunRecordDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.UploadSunshineRunPayloadDto
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * 解析后的本校阳光跑规则摘要。
 */
data class ResolvedRunRules(
    val genderCode: String,
    val paceMin: Double,
    val paceMax: Double,
    val distanceMeters: Double,
    val timeStartLabel: String,
    val timeEndLabel: String,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val effectiveWindowStartMinute: Int,
    val effectiveWindowEndMinute: Int,
    val isCrossMidnightWindow: Boolean,
    val runsPerWeek: Int?,
    val totalWeeks: Int?,
    val semesterRunsRequired: Int?,
    val checkpointCount: Int?,
)

/**
 * 上传后回读核验结果。
 */
data class UploadVerificationDrift(
    val missingFromServer: Boolean = false,
    val mismatchedFields: List<String> = emptyList(),
) {
    val hasWarning: Boolean
        get() = missingFromServer || mismatchedFields.isNotEmpty()
}

/**
 * 服务端指纹反推分组结果。
 */
data class FingerprintGroup(
    val distanceMeters: Double,
    val avgPace: Double,
    val durationMillis: Long,
    val records: List<SunshineRunRecordDto>,
)

/**
 * 阳光跑规则解析、跨零点时段折叠、配速安全边界裁剪、上传回读一致性核验与指纹反推引擎。
 */
object SchoolRunRuleResolver {
    const val DEFAULT_PACE_MIN = 3.0
    const val DEFAULT_PACE_MAX = 9.0
    const val DEFAULT_PACE_SAFETY_MARGIN = 0.10
    const val DEFAULT_DISTANCE_METERS = 2000.0
    const val DEFAULT_TIME_START = "06:00"
    const val DEFAULT_TIME_END = "00:00"
    const val MINUTES_PER_DAY = 1440
    private const val MINUTES_PER_HOUR = 60
    private const val DEFAULT_START_MINUTE = 360
    private const val INTEGER_TOLERANCE = 0.5
    private const val DISTANCE_TOLERANCE = 0.001
    private const val PACE_TOLERANCE = 0.01
    private const val SCALE_ONE_DECIMAL = 10.0
    private const val SCALE_TWO_DECIMALS = 100.0
    private val HOUR_MINUTE_REGEX = Regex("""^(\d{1,2}):(\d{2})$""")

    fun resolveRules(settings: SchoolRunSettingsDto): ResolvedRunRules {
        val gender = settings.gender.trim().ifEmpty { "0" }
        val isMale = gender == "0"
        val rawPaceMin = (if (isMale) settings.paceMinMale else settings.paceMinFemale)
            ?: settings.paceMin
            ?: DEFAULT_PACE_MIN
        val rawPaceMax = (if (isMale) settings.paceMaxMale else settings.paceMaxFemale)
            ?: settings.paceMax
            ?: DEFAULT_PACE_MAX
        val paceMin = min(rawPaceMin, rawPaceMax)
        val paceMax = max(rawPaceMin, rawPaceMax)
        val distance = (if (isMale) settings.totalDistanceMale else settings.totalDistanceFemale)
            ?: settings.sunshineRunDistance
            ?: DEFAULT_DISTANCE_METERS
        val startLabel = settings.timeStart?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_TIME_START
        val endLabel = settings.timeEnd?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_TIME_END
        val startMinute = parseHourMinute(startLabel, DEFAULT_START_MINUTE) % MINUTES_PER_DAY
        val endMinute = parseHourMinute(endLabel, 0) % MINUTES_PER_DAY
        val (winLo, winHi) = resolveStartWindow(startMinute, endMinute)
        val isCrossMidnight = endMinute in 1..startMinute
        return ResolvedRunRules(
            genderCode = gender,
            paceMin = paceMin,
            paceMax = paceMax,
            distanceMeters = distance,
            timeStartLabel = formatMinuteOfDay(startMinute),
            timeEndLabel = formatMinuteOfDay(endMinute),
            startMinuteOfDay = startMinute,
            endMinuteOfDay = endMinute,
            effectiveWindowStartMinute = winLo,
            effectiveWindowEndMinute = winHi,
            isCrossMidnightWindow = isCrossMidnight,
            runsPerWeek = settings.runsPerWeek,
            totalWeeks = settings.totalWeeks,
            semesterRunsRequired = settings.semesterRunsRequired,
            checkpointCount = settings.checkpointCount,
        )
    }

    /**
     * 将规则起止分钟折叠为当天有效区间 `[lo, hi)`。
     * 当出现 `06:00~00:30` 或 `06:00~00:00` 跨零点时段时取 `[start, 1440)`，避免退化或落到次日撞期。
     */
    fun resolveStartWindow(startMinute: Int, endMinute: Int): Pair<Int, Int> {
        val lo = ((startMinute % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        val hi = ((endMinute % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        return if (hi <= lo) lo to MINUTES_PER_DAY else lo to hi
    }

    /**
     * 解析 `HH:mm` 为当日分钟数，格式非法时返回 [defaultMinute]。
     */
    fun parseHourMinute(text: String?, defaultMinute: Int): Int {
        val match = HOUR_MINUTE_REGEX.matchEntire(text?.trim().orEmpty()) ?: return defaultMinute
        val hour = match.groupValues[1].toIntOrNull() ?: return defaultMinute
        val minute = match.groupValues[2].toIntOrNull() ?: return defaultMinute
        if (hour !in 0..24 || minute !in 0..59) return defaultMinute
        return (hour * MINUTES_PER_HOUR + minute).coerceAtMost(MINUTES_PER_DAY)
    }

    fun formatMinuteOfDay(minuteOfDay: Int): String {
        val clamped = ((minuteOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        return String.format(Locale.US, "%02d:%02d", clamped / MINUTES_PER_HOUR, clamped % MINUTES_PER_HOUR)
    }

    /**
     * 按本校规则安全内缩边界（±0.10 分/公里）裁剪目标配速区间。
     */
    fun resolveSafePaceRange(
        rules: ResolvedRunRules,
        centerPace: Double,
        paceBand: Double,
        overrideRange: Pair<Double, Double>? = null,
    ): Pair<Double, Double> {
        val safeLo = rules.paceMin + DEFAULT_PACE_SAFETY_MARGIN
        val safeHi = rules.paceMax - DEFAULT_PACE_SAFETY_MARGIN
        val (rawLo, rawHi) = if (overrideRange != null) {
            min(overrideRange.first, overrideRange.second) to max(overrideRange.first, overrideRange.second)
        } else {
            val halfBand = abs(paceBand)
            (centerPace - halfBand) to (centerPace + halfBand)
        }
        val clampedLo = max(rawLo, safeLo)
        val clampedHi = min(rawHi, safeHi)
        return if (clampedLo > clampedHi) {
            val fallback = centerPace.coerceIn(min(safeLo, safeHi), max(safeLo, safeHi))
            fallback to fallback
        } else {
            clampedLo to clampedHi
        }
    }

    /**
     * 上传后回读服务端落库字段一致性核验（对照 `sr_cli.py` `_compare`）。
     * 当服务端给出明确 `invalidReason` 判无效时不报 `valid` 静默翻转告警。
     */
    fun compareSentAndStored(
        sent: UploadSunshineRunPayloadDto,
        stored: SunshineRunRecordDto?,
    ): UploadVerificationDrift {
        if (stored == null) {
            return UploadVerificationDrift(missingFromServer = true)
        }
        val bad = mutableListOf<String>()
        if (abs(sent.totalDistance - stored.totalDistance) > DISTANCE_TOLERANCE) {
            bad.add("距离: 发 ${sent.totalDistance} / 存 ${stored.totalDistance}")
        }
        if (abs((sent.totalDuration - stored.totalDuration).toDouble()) > INTEGER_TOLERANCE) {
            bad.add("时长: 发 ${sent.totalDuration} / 存 ${stored.totalDuration}")
        }
        if (abs(sent.avgPace - stored.avgPace) > PACE_TOLERANCE) {
            bad.add("配速: 发 ${sent.avgPace} / 存 ${stored.avgPace}")
        }
        if (sent.checkPointsCount != stored.checkPointsCount) {
            bad.add("已打卡点: 发 ${sent.checkPointsCount} / 存 ${stored.checkPointsCount}")
        }
        if (sent.totalCheckPoints != stored.totalCheckPoints) {
            bad.add("总打卡点: 发 ${sent.totalCheckPoints} / 存 ${stored.totalCheckPoints}")
        }
        if (abs((sent.startTime - stored.startTime).toDouble()) > INTEGER_TOLERANCE) {
            bad.add("开始时间: 发 ${sent.startTime} / 存 ${stored.startTime}")
        }
        if (abs((sent.endTime - stored.endTime).toDouble()) > INTEGER_TOLERANCE) {
            bad.add("结束时间: 发 ${sent.endTime} / 存 ${stored.endTime}")
        }
        if (sent.valid != stored.valid && stored.invalidReason.isNullOrBlank()) {
            bad.add("有效标志: 发 ${sent.valid} / 存 ${stored.valid}")
        }
        return UploadVerificationDrift(missingFromServer = false, mismatchedFields = bad)
    }

    /**
     * 按 `(距离保留1位, 配速保留2位, 时长ms)` 对服务端记录分组并按数量降序排列，用于反推同批次记录。
     */
    fun extractFingerprintGroups(records: List<SunshineRunRecordDto>): List<FingerprintGroup> {
        if (records.isEmpty()) return emptyList()
        data class Sig(val dist1: Double, val pace2: Double, val durationMs: Long)
        val grouped = records.groupBy { rec ->
            Sig(
                dist1 = round(rec.totalDistance * SCALE_ONE_DECIMAL) / SCALE_ONE_DECIMAL,
                pace2 = round(rec.avgPace * SCALE_TWO_DECIMALS) / SCALE_TWO_DECIMALS,
                durationMs = rec.totalDuration,
            )
        }
        return grouped.entries
            .map { (sig, list) ->
                FingerprintGroup(
                    distanceMeters = sig.dist1,
                    avgPace = sig.pace2,
                    durationMillis = sig.durationMs,
                    records = list.sortedByDescending { it.startTime },
                )
            }
            .sortedByDescending { it.records.size }
    }
}
