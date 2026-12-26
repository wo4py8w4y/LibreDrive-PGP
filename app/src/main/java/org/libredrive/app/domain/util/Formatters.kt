package org.libredrive.app.domain.util

import java.util.Locale
import kotlin.math.abs

object Formatters {
    private val byteUnits = arrayOf("B", "KB", "MB", "GB", "TB", "PB")

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        if (safe < 1024L) return "$safe B"
        var value = safe.toDouble()
        var unitIndex = 0
        while (value >= 1024.0 && unitIndex < byteUnits.lastIndex) {
            value /= 1024.0
            unitIndex++
        }
        return if (value >= 100.0) {
            String.format(Locale.US, "%.0f %s", value, byteUnits[unitIndex])
        } else if (value >= 10.0) {
            String.format(Locale.US, "%.1f %s", value, byteUnits[unitIndex])
        } else {
            String.format(Locale.US, "%.2f %s", value, byteUnits[unitIndex])
        }
    }

    fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec.coerceAtLeast(0L))}/s"

    fun formatDuration(totalSeconds: Long): String {
        val clamped = totalSeconds.coerceAtLeast(0L)
        val hours = clamped / 3600L
        val minutes = (clamped % 3600L) / 60L
        val seconds = clamped % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatRelativeTime(epochMs: Long, nowMs: Long): String {
        if (epochMs <= 0L) return "Never"
        val deltaSec = (nowMs - epochMs) / 1000L
        val absSec = abs(deltaSec)
        val suffix = if (deltaSec >= 0L) "ago" else "from now"
        return when {
            absSec < 5L -> "Just now"
            absSec < 60L -> "${absSec}s $suffix"
            absSec < 3600L -> "${absSec / 60L}m $suffix"
            absSec < 86_400L -> "${absSec / 3600L}h $suffix"
            else -> "${absSec / 86_400L}d $suffix"
        }
    }

    fun estimateEtaSeconds(remainingBytes: Long, bytesPerSec: Long): Long? {
        if (remainingBytes <= 0L) return 0L
        if (bytesPerSec <= 0L) return null
        return ((remainingBytes + bytesPerSec - 1L) / bytesPerSec).coerceAtLeast(1L)
    }

    fun formatPercent(value: Float): String {
        val safe = value.coerceIn(0f, 100f)
        return if (safe < 1f && safe > 0f) {
            String.format(Locale.US, "%.1f%%", safe)
        } else if (safe < 10f && safe % 1f != 0f) {
            String.format(Locale.US, "%.1f%%", safe)
        } else {
            String.format(Locale.US, "%.0f%%", safe)
        }
    }
}
