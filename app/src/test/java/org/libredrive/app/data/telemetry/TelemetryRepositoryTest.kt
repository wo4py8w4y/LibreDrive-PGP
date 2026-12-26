package org.libredrive.app.data.telemetry

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.libredrive.app.domain.model.ApiEndpointCategory
import org.libredrive.app.domain.model.TransferDirection

class TelemetryRepositoryTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun tracksSpeedWindowPeakAverageAndTotals() {
        var now = 10_000L
        val repo = TelemetryRepository(clock = { now })

        repo.recordTransferBytes(TransferDirection.LOCAL_TO_DRIVE, 1000L, now)
        repo.recordTransferBytes(TransferDirection.LOCAL_TO_DRIVE, 500L, now + 200L)
        now = 11_000L
        repo.recordTransferBytes(TransferDirection.LOCAL_TO_DRIVE, 3000L, now)
        repo.recordTransferBytes(TransferDirection.DRIVE_TO_LOCAL, 2000L, now)

        val snap = repo.snapshot.value
        assertEquals(4500L, snap.totalUploadedBytes)
        assertEquals(2000L, snap.totalDownloadedBytes)
        assertEquals(3000L, snap.peakUploadBps)
        assertEquals(2000L, snap.peakDownloadBps)
        assertEquals(2250L, snap.avgUploadBps)
        assertEquals(3000L, snap.currentUploadBps)
        assertEquals(2, snap.speedHistory.size)
    }

    @Test
    fun tracksApiCountsLatencyP95AndSuccessRate() {
        val repo = TelemetryRepository(clock = { 100_000L })
        val latencies = listOf(10L, 20L, 30L, 40L, 50L, 60L, 70L, 80L, 90L, 500L)
        latencies.forEachIndexed { idx, ms ->
            repo.recordApiCall(
                method = "GET",
                sanitizedPath = "/drive/v3/files",
                category = ApiEndpointCategory.DRIVE_LIST,
                statusCode = if (idx == 9) 429 else 200,
                latencyMs = ms,
                requestBytes = 0L,
                responseBytes = 128L,
                isSuccess = idx != 9,
                errorSummary = if (idx == 9) "HTTP 429" else null,
                nowMs = 100_000L + idx,
            )
        }

        val snap = repo.snapshot.value
        assertEquals(10L, snap.totalApiCalls)
        assertEquals(9L, snap.successfulApiCalls)
        assertEquals(1L, snap.failedApiCalls)
        assertEquals(90f, snap.successRatePercent, 0.01f)
        assertEquals(95L, snap.avgLatencyMs)
        assertEquals(500L, snap.p95LatencyMs)
        assertEquals(10, snap.callsLastMinute)
        assertEquals(10L, snap.callsByCategory[ApiEndpointCategory.DRIVE_LIST])
    }

    @Test
    fun telemetryInterceptor_neverLeaksBearerTokensSecretsOrQueryCodes() {
        val repo = TelemetryRepository()
        val client = OkHttpClient.Builder()
            .addInterceptor(TelemetryInterceptor(repo))
            .build()

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))

        val bearerSecret = "ya29.ULTRA_SECRET_ACCESS_TOKEN_XYZ"
        val querySecret = "TOP_SECRET_AUTH_CODE_9876"
        val req = Request.Builder()
            .url(server.url("/drive/v3/files/1AbCdEfGhIjKlMnOpQrStUvWxYz012345?code=$querySecret&access_token=$bearerSecret"))
            .header("Authorization", "Bearer $bearerSecret")
            .get()
            .build()

        client.newCall(req).execute().close()

        val snapshotString = repo.snapshot.value.toString()
        val summaryJson = repo.exportSummaryJson()
        assertFalse("Access token must NEVER appear in telemetry", snapshotString.contains(bearerSecret))
        assertFalse("Query auth code must NEVER appear in telemetry", snapshotString.contains(querySecret))
        assertFalse("Access token must NEVER appear in exported JSON", summaryJson.contains(bearerSecret))
        assertFalse("Query auth code must NEVER appear in exported JSON", summaryJson.contains(querySecret))
        assertEquals("/drive/v3/files/{id}", repo.snapshot.value.recentCalls.first().sanitizedPath)
    }
}
