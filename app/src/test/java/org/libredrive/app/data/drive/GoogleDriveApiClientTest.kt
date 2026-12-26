package org.libredrive.app.data.drive

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.DriveFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class GoogleDriveApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var telemetry: TelemetryRepository
    private var tokenRefreshCalls = 0

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        telemetry = TelemetryRepository()
        tokenRefreshCalls = 0
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun makeClient(): GoogleDriveApiClient = GoogleDriveApiClient(
        httpClient = OkHttpClient(),
        tokenProvider = { force ->
            if (force) {
                tokenRefreshCalls++
                "refreshed-token"
            } else {
                "initial-token"
            }
        },
        telemetryRepository = telemetry,
        apiBaseUrl = server.url("").toString().trimEnd('/'),
        uploadBaseUrl = server.url("").toString().trimEnd('/'),
        retryDelayMsProvider = { 0L },
    )

    @Test
    fun getAbout_andListFilesWithEscapedQuery() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"user":{"displayName":"Ada","emailAddress":"ada@example.org"},"storageQuota":{"limit":"15000","usage":"5000","usageInDrive":"3000","usageInDriveTrash":"500"}}""",
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"files":[{"id":"f1","name":"O'Reilly.pdf","mimeType":"application/pdf","size":"123","quotaBytesUsed":"123","parents":["root"],"md5Checksum":"abc"}],"nextPageToken":"tok2"}""",
            ),
        )

        val client = makeClient()
        val about = client.getAbout()
        assertEquals("ada@example.org", about.user.emailAddress)
        assertEquals(10_000L, about.quota.freeBytes)
        assertEquals(2_000L, about.quota.otherServicesBytes)

        val page = client.listFiles(parentId = "root", searchQuery = "O'Reilly")
        assertEquals(1, page.files.size)
        assertEquals("tok2", page.nextPageToken)
        server.takeRequest()
        val listReq = server.takeRequest()
        val decodedQuery = listReq.requestUrl?.queryParameter("q").orEmpty()
        assertTrue("Single quote must be escaped in Drive query: $decodedQuery", decodedQuery.contains("O\\'Reilly"))
    }

    @Test
    fun zeroByteResumableUpload_omitsContentRange() = runTest {
        val sessionUrl = server.url("/upload/session-empty").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"empty1","name":"empty.txt","mimeType":"text/plain","size":"0","md5Checksum":"d41d8cd98f00b204e9800998ecf8427e"}""",
            ),
        )

        val result = makeClient().uploadFileResumable(
            name = "empty.txt",
            mimeType = "text/plain",
            parentId = "root",
            totalBytes = 0L,
            streamProvider = { ByteArrayInputStream(ByteArray(0)) },
        )

        assertEquals("empty1", result.remoteFile.id)
        assertEquals(0L, result.bytesUploaded)
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", result.localMd5Hex)

        server.takeRequest() // init
        val putReq = server.takeRequest()
        assertEquals("PUT", putReq.method)
        assertEquals(null, putReq.getHeader("Content-Range"))
    }

    @Test
    fun multiChunkUpload_handles308ResumeIncompleteAndPartialOffset() = runTest {
        val chunkSize = 262_144
        val totalSize = chunkSize + 1024
        val payload = ByteArray(totalSize) { (it % 251).toByte() }
        val expectedMd5 = MessageDigest.getInstance("MD5").digest(payload).joinToString("") { "%02x".format(it) }

        val sessionUrl = server.url("/upload/session-1").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        // Simulate server accepting first half of chunk 1 -> must resume from exact byte 100_000
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-99999"))
        // Server accepts remainder of chunk 1
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Range", "bytes=0-${chunkSize - 1}"))
        // Final chunk completes upload
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"up1","name":"big.bin","mimeType":"application/octet-stream","size":"$totalSize","md5Checksum":"$expectedMd5"}""",
            ),
        )

        val result = makeClient().uploadFileResumable(
            name = "big.bin",
            mimeType = "application/octet-stream",
            parentId = "root",
            totalBytes = totalSize.toLong(),
            chunkSizeBytes = chunkSize,
            streamProvider = { ByteArrayInputStream(payload) },
        )

        assertEquals("up1", result.remoteFile.id)
        assertEquals(expectedMd5, result.localMd5Hex)
        assertEquals(totalSize.toLong(), result.bytesUploaded)

        server.takeRequest() // init
        val req1 = server.takeRequest()
        assertEquals("bytes 0-${chunkSize - 1}/$totalSize", req1.getHeader("Content-Range"))
        req1.body.clear()

        val req2 = server.takeRequest()
        assertEquals("bytes 100000-${chunkSize - 1}/$totalSize", req2.getHeader("Content-Range"))
        assertEquals(chunkSize - 100_000, req2.body.size.toInt())
        val req2Bytes = req2.body.readByteArray()
        assertEquals("Mid-chunk resume byte must match exact offset", payload[100_000], req2Bytes[0])

        val req3 = server.takeRequest()
        assertEquals("bytes $chunkSize-${totalSize - 1}/$totalSize", req3.getHeader("Content-Range"))
        assertEquals(1024, req3.body.size.toInt())
    }

    @Test
    fun retriesOn401WithTokenRefresh_andRetriesOn429Backoff() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401,"message":"Invalid credentials"}}"""))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"code":429,"message":"Rate limited"}}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"user":{"displayName":"User","emailAddress":"u@example.org"},"storageQuota":{"usage":"1"}}""",
            ),
        )

        val about = makeClient().getAbout()
        assertEquals("u@example.org", about.user.emailAddress)
        assertEquals(1, tokenRefreshCalls)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun downloadFile_exportsGoogleDocAsPdf() = runTest {
        val docFile = DriveFile(
            id = "doc1",
            name = "DesignSpec",
            mimeType = "application/vnd.google-apps.document",
            sizeBytes = 0L,
            quotaBytesUsed = 0L,
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = null,
            trashed = false,
            starred = false,
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("%PDF-1.7 fake"))

        val out = ByteArrayOutputStream()
        val result = makeClient().downloadFile(docFile, outputStreamProvider = { out })
        assertEquals("application/pdf", result.exportedMimeType)
        assertEquals("%PDF-1.7 fake", out.toString("UTF-8"))
        val req = server.takeRequest()
        assertTrue(req.path!!.startsWith("/drive/v3/files/doc1/export"))
        assertEquals("application/pdf", req.requestUrl?.queryParameter("mimeType"))
    }
}
