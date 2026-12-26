package org.libredrive.app.data.telemetry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.libredrive.app.domain.model.ApiCallRecord
import org.libredrive.app.domain.model.ApiEndpointCategory
import org.libredrive.app.domain.model.SpeedSample
import org.libredrive.app.domain.model.TelemetrySnapshot
import org.libredrive.app.domain.model.TransferDirection
import java.util.EnumMap
import kotlin.math.ceil

class TelemetryRepository(
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val recentCalls = ArrayDeque<ApiCallRecord>()
    private val latenciesMs = ArrayDeque<Long>()
    private val callTimestamps = ArrayDeque<Long>()
    private val callsByCategory = EnumMap<ApiEndpointCategory, Long>(ApiEndpointCategory::class.java)
    private val speedBuckets = ArrayDeque<MutableSpeedBucket>()

    private var nextCallId = 1L
    private var totalApiCalls = 0L
    private var successfulApiCalls = 0L
    private var failedApiCalls = 0L
    private var totalUploadedBytes = 0L
    private var totalDownloadedBytes = 0L
    private var peakUploadBps = 0L
    private var peakDownloadBps = 0L
    private var tokenRefreshCount = 0
    private var lastRefreshEpochMs: Long? = null
    private var sessionStartedAtMs = clock()

    private val _snapshot = MutableStateFlow(TelemetrySnapshot(sessionStartedAtMs = sessionStartedAtMs))
    val snapshot: StateFlow<TelemetrySnapshot> = _snapshot.asStateFlow()

    fun recordTransferBytes(direction: TransferDirection, deltaBytes: Long, nowMs: Long = clock()) {
        if (deltaBytes <= 0L) return
        synchronized(lock) {
            val bucketSec = nowMs / 1000L
            val bucket = findOrCreateBucketLocked(bucketSec)
            when (direction) {
                TransferDirection.LOCAL_TO_DRIVE -> {
                    bucket.uploadBytes += deltaBytes
                    totalUploadedBytes += deltaBytes
                    if (bucket.uploadBytes > peakUploadBps) {
                        peakUploadBps = bucket.uploadBytes
                    }
                }
                TransferDirection.DRIVE_TO_LOCAL -> {
                    bucket.downloadBytes += deltaBytes
                    totalDownloadedBytes += deltaBytes
                    if (bucket.downloadBytes > peakDownloadBps) {
                        peakDownloadBps = bucket.downloadBytes
                    }
                }
            }
            pruneBucketsLocked(bucketSec)
            emitLocked(nowMs)
        }
    }

    fun recordApiCall(
        method: String,
        sanitizedPath: String,
        category: ApiEndpointCategory,
        statusCode: Int,
        latencyMs: Long,
        requestBytes: Long,
        responseBytes: Long,
        isSuccess: Boolean,
        errorSummary: String? = null,
        nowMs: Long = clock(),
    ) {
        synchronized(lock) {
            val safeError = errorSummary?.take(120)
            val record = ApiCallRecord(
                id = nextCallId++,
                timestampMs = nowMs,
                method = method.uppercase(),
                sanitizedPath = sanitizedPath,
                category = category,
                statusCode = statusCode,
                latencyMs = latencyMs.coerceAtLeast(0L),
                requestBytes = requestBytes.coerceAtLeast(0L),
                responseBytes = responseBytes.coerceAtLeast(0L),
                isSuccess = isSuccess,
                errorSummary = safeError,
            )

            totalApiCalls++
            if (isSuccess) successfulApiCalls++ else failedApiCalls++
            callsByCategory[category] = (callsByCategory[category] ?: 0L) + 1L

            recentCalls.addFirst(record)
            while (recentCalls.size > MAX_RECENT_CALLS) {
                recentCalls.removeLast()
            }

            latenciesMs.addLast(record.latencyMs)
            while (latenciesMs.size > MAX_LATENCY_WINDOW) {
                latenciesMs.removeFirst()
            }

            callTimestamps.addLast(nowMs)
            pruneCallTimestampsLocked(nowMs)

            emitLocked(nowMs)
        }
    }

    fun recordTokenRefresh(nowMs: Long = clock()) {
        synchronized(lock) {
            tokenRefreshCount++
            lastRefreshEpochMs = nowMs
            emitLocked(nowMs)
        }
    }

    fun refreshTimeWindow(nowMs: Long = clock()) {
        synchronized(lock) {
            pruneCallTimestampsLocked(nowMs)
            pruneBucketsLocked(nowMs / 1000L)
            emitLocked(nowMs)
        }
    }

    fun resetSession(nowMs: Long = clock()) {
        synchronized(lock) {
            recentCalls.clear()
            latenciesMs.clear()
            callTimestamps.clear()
            callsByCategory.clear()
            speedBuckets.clear()
            totalApiCalls = 0L
            successfulApiCalls = 0L
            failedApiCalls = 0L
            totalUploadedBytes = 0L
            totalDownloadedBytes = 0L
            peakUploadBps = 0L
            peakDownloadBps = 0L
            tokenRefreshCount = 0
            lastRefreshEpochMs = null
            sessionStartedAtMs = nowMs
            emitLocked(nowMs)
        }
    }

    fun exportSummaryJson(): String {
        val snap = _snapshot.value
        val obj = buildJsonObject {
            put("sessionStartedAtMs", snap.sessionStartedAtMs)
            put("totalUploadedBytes", snap.totalUploadedBytes)
            put("totalDownloadedBytes", snap.totalDownloadedBytes)
            put("peakUploadBps", snap.peakUploadBps)
            put("peakDownloadBps", snap.peakDownloadBps)
            put("avgUploadBps", snap.avgUploadBps)
            put("avgDownloadBps", snap.avgDownloadBps)
            put("totalApiCalls", snap.totalApiCalls)
            put("successfulApiCalls", snap.successfulApiCalls)
            put("failedApiCalls", snap.failedApiCalls)
            put("avgLatencyMs", snap.avgLatencyMs)
            put("p95LatencyMs", snap.p95LatencyMs)
            put("callsLastMinute", snap.callsLastMinute)
            put("tokenRefreshCount", snap.tokenRefreshCount)
        }
        return Json.encodeToString(obj)
    }

    private fun findOrCreateBucketLocked(epochSec: Long): MutableSpeedBucket {
        val last = speedBuckets.lastOrNull()
        if (last != null && last.epochSec == epochSec) return last
        if (last != null && epochSec < last.epochSec) {
            val match = speedBuckets.firstOrNull { it.epochSec == epochSec }
            if (match != null) return match
            val created = MutableSpeedBucket(epochSec = epochSec)
            val insertIdx = speedBuckets.indexOfFirst { it.epochSec > epochSec }
            if (insertIdx >= 0) {
                speedBuckets.add(insertIdx, created)
            } else {
                speedBuckets.addLast(created)
            }
            return created
        }
        val created = MutableSpeedBucket(epochSec = epochSec)
        speedBuckets.addLast(created)
        return created
    }

    private fun pruneBucketsLocked(currentEpochSec: Long) {
        val minEpochSec = currentEpochSec - SPEED_WINDOW_SECONDS + 1L
        while (speedBuckets.isNotEmpty() && speedBuckets.first().epochSec < minEpochSec) {
            speedBuckets.removeFirst()
        }
    }

    private fun pruneCallTimestampsLocked(nowMs: Long) {
        val cutoff = nowMs - 60_000L
        while (callTimestamps.isNotEmpty() && callTimestamps.first() < cutoff) {
            callTimestamps.removeFirst()
        }
    }

    private fun emitLocked(nowMs: Long) {
        val currentSec = nowMs / 1000L
        val samples = speedBuckets.map {
            SpeedSample(
                timestampMs = it.epochSec * 1000L,
                uploadBytesPerSec = it.uploadBytes,
                downloadBytesPerSec = it.downloadBytes,
            )
        }

        val currentBucket = speedBuckets.lastOrNull { it.epochSec == currentSec }
        val currentUploadBps = currentBucket?.uploadBytes ?: 0L
        val currentDownloadBps = currentBucket?.downloadBytes ?: 0L

        val activeUploadSamples = speedBuckets.filter { it.uploadBytes > 0L }
        val avgUploadBps = if (activeUploadSamples.isEmpty()) {
            0L
        } else {
            activeUploadSamples.sumOf { it.uploadBytes } / activeUploadSamples.size
        }

        val activeDownloadSamples = speedBuckets.filter { it.downloadBytes > 0L }
        val avgDownloadBps = if (activeDownloadSamples.isEmpty()) {
            0L
        } else {
            activeDownloadSamples.sumOf { it.downloadBytes } / activeDownloadSamples.size
        }

        val sortedLatencies = latenciesMs.sorted()
        val avgLatencyMs = if (sortedLatencies.isEmpty()) {
            0L
        } else {
            sortedLatencies.sum() / sortedLatencies.size
        }
        val p95LatencyMs = if (sortedLatencies.isEmpty()) {
            0L
        } else {
            val idx = (ceil(sortedLatencies.size * 0.95).toInt() - 1).coerceIn(0, sortedLatencies.lastIndex)
            sortedLatencies[idx]
        }

        val categoryMap = EnumMap<ApiEndpointCategory, Long>(ApiEndpointCategory::class.java).apply {
            putAll(callsByCategory)
        }

        _snapshot.value = TelemetrySnapshot(
            currentUploadBps = currentUploadBps,
            currentDownloadBps = currentDownloadBps,
            peakUploadBps = peakUploadBps,
            peakDownloadBps = peakDownloadBps,
            avgUploadBps = avgUploadBps,
            avgDownloadBps = avgDownloadBps,
            totalUploadedBytes = totalUploadedBytes,
            totalDownloadedBytes = totalDownloadedBytes,
            speedHistory = samples,
            totalApiCalls = totalApiCalls,
            successfulApiCalls = successfulApiCalls,
            failedApiCalls = failedApiCalls,
            avgLatencyMs = avgLatencyMs,
            p95LatencyMs = p95LatencyMs,
            callsLastMinute = callTimestamps.size,
            callsByCategory = categoryMap,
            recentCalls = recentCalls.toList(),
            tokenRefreshCount = tokenRefreshCount,
            lastRefreshEpochMs = lastRefreshEpochMs,
            sessionStartedAtMs = sessionStartedAtMs,
        )
    }

    private data class MutableSpeedBucket(
        val epochSec: Long,
        var uploadBytes: Long = 0L,
        var downloadBytes: Long = 0L,
    )

    companion object {
        const val SPEED_WINDOW_SECONDS = 60
        private const val MAX_RECENT_CALLS = 100
        private const val MAX_LATENCY_WINDOW = 200
    }
}
