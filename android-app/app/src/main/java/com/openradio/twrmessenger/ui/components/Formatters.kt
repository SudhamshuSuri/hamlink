package com.openradio.twrmessenger.ui.components

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Placeholder shown whenever a value is absent or null. Never invent a value. */
const val NO_VALUE = "—"

fun formatClockTime(epochMs: Long): String =
    DateTimeFormatter.ofPattern("HH:mm:ss", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))

fun formatDateTime(epochMs: Long): String =
    DateTimeFormatter.ofPattern("dd MMM HH:mm:ss", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))

/** Formats an uptime in seconds as e.g. "2m 05s" / "1h 02m 05s" / "3d 04h 05m"; null becomes "—". */
fun formatUptime(seconds: Long?): String {
    if (seconds == null || seconds < 0) return NO_VALUE
    val days = seconds / 86_400
    val hours = (seconds % 86_400) / 3_600
    val minutes = (seconds % 3_600) / 60
    val secs = seconds % 60
    return when {
        days > 0 -> "${days}d ${hours}h ${minutes}m"
        hours > 0 -> "${hours}h ${minutes}m ${secs}s"
        minutes > 0 -> "${minutes}m ${secs}s"
        else -> "${secs}s"
    }
}
