package org.libredrive.app.domain.model

enum class ApiEndpointCategory(val displayName: String) {
    AUTH_TOKEN("OAuth Token"),
    DRIVE_ABOUT("Quota / About"),
    DRIVE_LIST("List / Search"),
    DRIVE_UPLOAD("Upload"),
    DRIVE_DOWNLOAD("Download"),
    DRIVE_MUTATE("Create / Move / Edit"),
    OTHER("Other"),
}

data class SpeedSample(
    val timestampMs: Long,
    val uploadBytesPerSec: Long,
    val downloadBytesPerSec: Long,
)

data class ApiCallRecord(
    val id: Long,
    val timestampMs: Long,
    val method: String,
    val sanitizedPath: String,
    val category: ApiEndpointCategory,
    val statusCode: Int,
    val latencyMs: Long,
    val requestBytes: Long,
    val responseBytes: Long,
    val isSuccess: Boolean,
    val errorSummary: String? = null,
)

data class TelemetrySnapshot(
    val currentUploadBps: Long = 0L,
    val currentDownloadBps: Long = 0L,
    val peakUploadBps: Long = 0L,
    val peakDownloadBps: Long = 0L,
    val avgUploadBps: Long = 0L,
    val avgDownloadBps: Long = 0L,
    val totalUploadedBytes: Long = 0L,
    val totalDownloadedBytes: Long = 0L,
    val speedHistory: List<SpeedSample> = emptyList(),
    val totalApiCalls: Long = 0L,
    val successfulApiCalls: Long = 0L,
    val failedApiCalls: Long = 0L,
    val avgLatencyMs: Long = 0L,
    val p95LatencyMs: Long = 0L,
    val callsLastMinute: Int = 0,
    val callsByCategory: Map<ApiEndpointCategory, Long> = emptyMap(),
    val recentCalls: List<ApiCallRecord> = emptyList(),
    val tokenRefreshCount: Int = 0,
    val lastRefreshEpochMs: Long? = null,
    val sessionStartedAtMs: Long = 0L,
) {
    val successRatePercent: Float
        get() = if (totalApiCalls == 0L) 100f else (successfulApiCalls.toDouble() / totalApiCalls.toDouble() * 100.0).toFloat()
}
