package io.github.onprs.universitytoolbox.feature.schoolrun.impl.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.R
import io.github.onprs.universitytoolbox.feature.schoolrun.impl.data.remote.SchoolRunBackendPreset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val METERS_PER_KM = 1000.0
private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600
private const val MILLIS_PER_SECOND = 1000L

private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
private val SHORT_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)
private val FULL_DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

/** 格式化距离（不足 1 km 显示米，否则保留 2 位小数公里）。 */
fun formatRunDistance(meters: Double): String = if (meters < METERS_PER_KM) {
    String.format(Locale.US, "%.0f m", meters)
} else {
    String.format(Locale.US, "%.2f km", meters / METERS_PER_KM)
}

/** 格式化配速为 `5'36"` 形式。 */
fun formatRunPace(paceMinPerKm: Double): String {
    if (paceMinPerKm <= 0.0) return "0'00\""
    val mins = paceMinPerKm.toInt()
    val secs = ((paceMinPerKm - mins) * SECONDS_PER_MINUTE).toInt().coerceIn(0, SECONDS_PER_MINUTE - 1)
    return String.format(Locale.US, "%d'%02d\"", mins, secs)
}

/** 格式化时长（毫秒）。 */
fun formatRunDurationMillis(durationMs: Long): String {
    val totalSeconds = (durationMs / MILLIS_PER_SECOND).coerceAtLeast(0L)
    return formatRunDurationSeconds(totalSeconds)
}

/** 格式化时长（秒）。 */
fun formatRunDurationSeconds(totalSeconds: Long): String {
    val safe = totalSeconds.coerceAtLeast(0L)
    val hours = safe / SECONDS_PER_HOUR
    val minutes = (safe % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE
    val seconds = safe % SECONDS_PER_MINUTE
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

fun formatEpochDateTime(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
    DATE_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))

fun formatEpochShortDateTime(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
    SHORT_DATE_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))

fun formatEpochFullDateTime(epochMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
    FULL_DATE_TIME_FORMATTER.format(Instant.ofEpochMilli(epochMs).atZone(zoneId))

@Composable
fun backendPresetLabel(presetKey: String): String = when (SchoolRunBackendPreset.fromKey(presetKey)) {
    SchoolRunBackendPreset.V1 -> stringResource(R.string.schoolrun_backend_v1_short)
    SchoolRunBackendPreset.V2 -> stringResource(R.string.schoolrun_backend_v2_short)
    SchoolRunBackendPreset.CUSTOM -> stringResource(R.string.schoolrun_backend_custom_short)
}

@Composable
fun SchoolRunMetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
