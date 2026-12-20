package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import io.github.onprs.universitytoolbox.core.designsystem.theme.ToolboxRadius
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.AssignedCheckpointDto
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.LatLngPointDto
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

private data class TrackCanvasPalette(
    val zoneFill: Color,
    val zoneStroke: Color,
    val track: Color,
    val checkpoint: Color,
    val checkpointHalo: Color,
    val start: Color,
    val end: Color,
)

private class TrackProjection(
    private val cosLat: Double,
    private val minX: Double,
    private val maxY: Double,
    private val scale: Double,
    private val offsetX: Float,
    private val offsetY: Float,
) {
    fun project(pt: LatLngPointDto): Offset {
        val x = offsetX + ((pt.longitude * cosLat - minX) * scale).toFloat()
        val y = offsetY + ((maxY - pt.latitude) * scale).toFloat()
        return Offset(x, y)
    }

    companion object {
        fun compute(points: List<LatLngPointDto>, widthPx: Float, heightPx: Float, padPx: Float): TrackProjection {
            val usableW = (widthPx - padPx * 2f).coerceAtLeast(1f)
            val usableH = (heightPx - padPx * 2f).coerceAtLeast(1f)
            val avgLat = points.map { it.latitude }.average()
            val cosLat = cos(Math.toRadians(avgLat)).coerceAtLeast(MIN_COS_LAT)

            var minX = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            for (pt in points) {
                val px = pt.longitude * cosLat
                val py = pt.latitude
                minX = min(minX, px)
                maxX = max(maxX, px)
                minY = min(minY, py)
                maxY = max(maxY, py)
            }
            val spanX = max(maxX - minX, MIN_COORD_SPAN)
            val spanY = max(maxY - minY, MIN_COORD_SPAN)
            val scale = min(usableW / spanX, usableH / spanY)
            return TrackProjection(
                cosLat = cosLat,
                minX = minX,
                maxY = maxY,
                scale = scale,
                offsetX = padPx + (usableW - spanX * scale).toFloat() / 2f,
                offsetY = padPx + (usableH - spanY * scale).toFloat() / 2f,
            )
        }
    }
}

/**
 * 离线矢量轨迹与打卡点预览画布：
 * - 自动对校园电子围栏、打卡点与 1 Hz 模拟轨迹计算等比例经纬度投影；
 * - 清晰呈现闭合轨迹平滑度、GPS 漂移细节及各打卡点覆盖情况。
 */
@Composable
fun TrackPreviewCanvas(
    checkpoints: List<AssignedCheckpointDto>,
    trackPoints: List<LatLngPointDto>,
    campusZone: List<LatLngPointDto>,
    modifier: Modifier = Modifier,
) {
    val bgColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    val palette = TrackCanvasPalette(
        zoneFill = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
        zoneStroke = MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f),
        track = MaterialTheme.colorScheme.primary,
        checkpoint = MaterialTheme.colorScheme.tertiary,
        checkpointHalo = MaterialTheme.colorScheme.tertiaryContainer,
        start = MaterialTheme.colorScheme.primary,
        end = MaterialTheme.colorScheme.error,
    )
    val focusPoints = buildList {
        checkpoints.forEach { add(LatLngPointDto(it.latitude, it.longitude)) }
        addAll(trackPoints)
    }.ifEmpty { campusZone }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(210.dp)
            .clip(RoundedCornerShape(ToolboxRadius.card))
            .background(bgColor),
    ) {
        if (focusPoints.isEmpty()) return@Box
        Canvas(modifier = Modifier.fillMaxSize()) {
            val projection = TrackProjection.compute(
                points = focusPoints,
                widthPx = size.width,
                heightPx = size.height,
                padPx = PREVIEW_PADDING_DP.dp.toPx(),
            )
            drawZonePolygon(campusZone, projection, palette)
            drawTrackPolyline(trackPoints, projection, palette)
            drawCheckpointMarkers(checkpoints, projection, palette)
        }
    }
}

private fun DrawScope.drawZonePolygon(
    campusZone: List<LatLngPointDto>,
    projection: TrackProjection,
    palette: TrackCanvasPalette,
) {
    if (campusZone.size < MIN_POLYGON_POINTS) return
    val zonePath = Path().apply {
        campusZone.forEachIndexed { idx, pt ->
            val p = projection.project(pt)
            if (idx == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
        }
        close()
    }
    drawPath(path = zonePath, color = palette.zoneFill)
    drawPath(path = zonePath, color = palette.zoneStroke, style = Stroke(width = 1.5.dp.toPx()))
}

private fun DrawScope.drawTrackPolyline(
    trackPoints: List<LatLngPointDto>,
    projection: TrackProjection,
    palette: TrackCanvasPalette,
) {
    if (trackPoints.size < 2) return
    val step = max(1, trackPoints.size / MAX_DRAW_SEGMENTS)
    val trackPath = Path().apply {
        val first = projection.project(trackPoints.first())
        moveTo(first.x, first.y)
        var i = step
        while (i < trackPoints.size) {
            val p = projection.project(trackPoints[i])
            lineTo(p.x, p.y)
            i += step
        }
        val last = projection.project(trackPoints.last())
        lineTo(last.x, last.y)
    }
    drawPath(
        path = trackPath,
        color = palette.track,
        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    drawCircle(color = palette.start, radius = 5.dp.toPx(), center = projection.project(trackPoints.first()))
    drawCircle(color = palette.end, radius = 4.5.dp.toPx(), center = projection.project(trackPoints.last()))
}

private fun DrawScope.drawCheckpointMarkers(
    checkpoints: List<AssignedCheckpointDto>,
    projection: TrackProjection,
    palette: TrackCanvasPalette,
) {
    checkpoints.forEach { cp ->
        val center = projection.project(LatLngPointDto(cp.latitude, cp.longitude))
        drawCircle(color = palette.checkpointHalo, radius = 9.dp.toPx(), center = center)
        drawCircle(color = palette.checkpoint, radius = 5.dp.toPx(), center = center)
    }
}

private const val PREVIEW_PADDING_DP = 18
private const val MIN_COS_LAT = 0.01
private const val MIN_COORD_SPAN = 1e-5
private const val MIN_POLYGON_POINTS = 3
private const val MAX_DRAW_SEGMENTS = 600
