package io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 服务端返回的学校选项（来自 `GET /login/schoolOptions`）。
 */
@Serializable
data class SchoolOptionDto(val id: Long, val schoolId: String, val schoolName: String)

/**
 * 老平台（whf）登录结果。
 */
data class WhfLoginResult(val token: String, val name: String, val userId: String)

/**
 * PE 平台登录结果。
 */
data class CampusLoginResult(val token: String, val tokenSubject: String?)

/**
 * 经纬度坐标点（用于上传 `pathPoints` 与围栏坐标）。
 */
@Serializable
data class LatLngPointDto(val latitude: Double, val longitude: Double)

/**
 * 服务端分配的打卡点。
 */
@Serializable
data class AssignedCheckpointDto(
    val id: Long = 0L,
    val name: String = "",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val order: Int = 0,
)

/**
 * 分配打卡点响应（来自 `POST /sunshine-run/assign-checkpoints`）。
 */
@Serializable
data class CheckpointAssignResponseDto(
    val checkpoints: List<AssignedCheckpointDto> = emptyList(),
    val totalCheckPoints: Int = 0,
    val requiredDistanceMeters: Double? = null,
    val poolId: Long? = null,
    val poolName: String? = null,
    val groupKey: String? = null,
    val groupName: String? = null,
    val schoolZone: List<LatLngPointDto> = emptyList(),
)

/**
 * 阳光跑统计汇总（来自 `GET /sunshine-run/my-stats`）。
 */
@Serializable
data class SchoolRunStatsDto(
    val totalRuns: Int = 0,
    val totalDistance: Double = 0.0,
    val totalDuration: Long = 0L,
    val totalCalories: Int = 0,
    val validRuns: Int = 0,
    val semesterRunsRequired: Int = 0,
)

/**
 * 阳光跑本校规则设置（来自 `GET /sunshine-run/my-settings`）。
 */
@Serializable
data class SchoolRunSettingsDto(
    val gender: String = "0",
    val paceMin: Double? = null,
    val paceMax: Double? = null,
    val paceMinMale: Double? = null,
    val paceMaxMale: Double? = null,
    val paceMinFemale: Double? = null,
    val paceMaxFemale: Double? = null,
    val totalDistanceMale: Double? = null,
    val totalDistanceFemale: Double? = null,
    val sunshineRunDistance: Double? = null,
    val timeStart: String? = null,
    val timeEnd: String? = null,
    val runsPerWeek: Int? = null,
    val totalWeeks: Int? = null,
    val semesterRunsRequired: Int? = null,
    val checkpointCount: Int? = null,
)

/**
 * 阳光跑单条记录（来自 `GET /sunshine-run/my-records` 与 `GET /sunshine-run/records/{id}`）。
 */
@Serializable
data class SunshineRunRecordDto(
    val id: String = "",
    val userName: String = "",
    val studentId: String = "",
    val className: String? = null,
    val startTime: Long = 0L,
    val endTime: Long = 0L,
    val totalDistance: Double = 0.0,
    val totalDuration: Long = 0L,
    val avgPace: Double = 0.0,
    val calories: Int = 0,
    val checkPointsCount: Int = 0,
    val totalCheckPoints: Int = 0,
    val createdAt: Long? = null,
    val valid: Boolean = false,
    val invalidReason: String? = null,
    val manualReviewStatus: Int = 0,
    val manualReviewRemark: String? = null,
)

/**
 * 阳光跑上传明文载荷（严格对齐服务端 14 个核心业务字段）。
 */
@Serializable
data class UploadSunshineRunPayloadDto(
    val startTime: Long,
    val endTime: Long,
    val totalDistance: Double,
    val totalDuration: Long,
    val avgPace: Double,
    val calories: Int,
    val checkPointsCount: Int,
    val totalCheckPoints: Int,
    val pathPoints: List<LatLngPointDto>,
    val valid: Boolean = true,
    val invalidReason: String? = null,
    val runMode: String = SchoolRunProtocolConstants.RUN_MODE_ON_CAMPUS,
    val halfDistanceFaceRequired: Boolean = false,
    val halfDistanceFaceVerified: Boolean = false,
)

/**
 * 上传接口响应结构。
 */
data class UploadRunResponse(val success: Boolean, val message: String, val record: SunshineRunRecordDto?)

/**
 * 宽容 JSON 字段读取工具，兼容后端 Map 响应中字符串与数字混用的场景。
 */
internal object SchoolRunJsonHelper {
    fun stringOrNull(obj: JsonObject?, key: String): String? {
        val primitive = obj?.get(key) as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    }

    fun doubleOrNull(obj: JsonObject?, key: String): Double? {
        val primitive = obj?.get(key) as? JsonPrimitive ?: return null
        return primitive.doubleOrNull ?: primitive.contentOrNull?.trim()?.toDoubleOrNull()
    }

    fun intOrNull(obj: JsonObject?, key: String): Int? {
        val primitive = obj?.get(key) as? JsonPrimitive ?: return null
        return primitive.intOrNull ?: primitive.doubleOrNull?.toInt() ?: primitive.contentOrNull?.trim()?.toIntOrNull()
    }

    fun longOrNull(obj: JsonObject?, key: String): Long? {
        val primitive = obj?.get(key) as? JsonPrimitive ?: return null
        return primitive.longOrNull ?: primitive.contentOrNull?.trim()?.toLongOrNull()
    }

    fun booleanOrNull(obj: JsonObject?, key: String): Boolean? {
        val primitive = obj?.get(key) as? JsonPrimitive ?: return null
        return primitive.booleanOrNull ?: when (primitive.contentOrNull?.trim()?.lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
    }

    fun objectOrNull(obj: JsonObject?, key: String): JsonObject? = obj?.get(key) as? JsonObject

    fun arrayOrNull(obj: JsonObject?, key: String): JsonArray? = obj?.get(key) as? JsonArray

    fun parseSettings(data: JsonObject?): SchoolRunSettingsDto = SchoolRunSettingsDto(
        gender = stringOrNull(data, "gender") ?: "0",
        paceMin = doubleOrNull(data, "paceMin"),
        paceMax = doubleOrNull(data, "paceMax"),
        paceMinMale = doubleOrNull(data, "paceMinMale"),
        paceMaxMale = doubleOrNull(data, "paceMaxMale"),
        paceMinFemale = doubleOrNull(data, "paceMinFemale"),
        paceMaxFemale = doubleOrNull(data, "paceMaxFemale"),
        totalDistanceMale = doubleOrNull(data, "totalDistanceMale"),
        totalDistanceFemale = doubleOrNull(data, "totalDistanceFemale"),
        sunshineRunDistance = doubleOrNull(data, "sunshineRunDistance"),
        timeStart = stringOrNull(data, "timeStart"),
        timeEnd = stringOrNull(data, "timeEnd"),
        runsPerWeek = intOrNull(data, "runsPerWeek"),
        totalWeeks = intOrNull(data, "totalWeeks"),
        semesterRunsRequired = intOrNull(data, "semesterRunsRequired"),
        checkpointCount = intOrNull(data, "checkpointCount"),
    )

    fun parseSchoolZone(element: JsonElement?): List<LatLngPointDto> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val lat = doubleOrNull(obj, "latitude") ?: doubleOrNull(obj, "lat") ?: return@mapNotNull null
            val lng = doubleOrNull(obj, "longitude") ?: doubleOrNull(obj, "lng") ?: return@mapNotNull null
            LatLngPointDto(latitude = lat, longitude = lng)
        }
    }

    fun parseCheckpointAssign(data: JsonObject?): CheckpointAssignResponseDto {
        if (data == null) return CheckpointAssignResponseDto()
        val checkpointsArray = arrayOrNull(data, "checkpoints").orEmpty()
        val checkpoints = checkpointsArray.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val lat = doubleOrNull(obj, "latitude") ?: doubleOrNull(obj, "lat") ?: return@mapNotNull null
            val lng = doubleOrNull(obj, "longitude") ?: doubleOrNull(obj, "lng") ?: return@mapNotNull null
            AssignedCheckpointDto(
                id = longOrNull(obj, "id") ?: 0L,
                name = stringOrNull(obj, "name").orEmpty(),
                latitude = lat,
                longitude = lng,
                order = intOrNull(obj, "order") ?: 0,
            )
        }
        return CheckpointAssignResponseDto(
            checkpoints = checkpoints,
            totalCheckPoints = intOrNull(data, "totalCheckPoints") ?: checkpoints.size,
            requiredDistanceMeters = doubleOrNull(data, "requiredDistanceMeters"),
            poolId = longOrNull(data, "poolId"),
            poolName = stringOrNull(data, "poolName"),
            groupKey = stringOrNull(data, "groupKey"),
            groupName = stringOrNull(data, "groupName"),
            schoolZone = parseSchoolZone(data["schoolZone"]),
        )
    }
}
