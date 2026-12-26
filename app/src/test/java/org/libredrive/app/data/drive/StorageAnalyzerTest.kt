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
import org.libredrive.app.domain.model.FileCategory

class StorageAnalyzerTest {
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
    fun analyzesQuotaCategoriesFoldersWithCycleGuardAndDuplicates() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"user":{"displayName":"Ada","emailAddress":"ada@example.org"},"storageQuota":{"limit":"100000","usage":"12000","usageInDrive":"10000","usageInDriveTrash":"500"}}""",
            ),
        )
        // Page 1 includes a cyclic folder reference (folderA <-> folderB)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "nextPageToken": "page2",
                  "files": [
                    {"id":"folderA","name":"VideosFolder","mimeType":"application/vnd.google-apps.folder","parents":["folderB"]},
                    {"id":"folderB","name":"ArchiveRoot","mimeType":"application/vnd.google-apps.folder","parents":["folderA"]},
                    {"id":"v1","name":"clip.mp4","mimeType":"video/mp4","size":"4000","quotaBytesUsed":"4000","parents":["folderA"],"md5Checksum":"md5vid"},
                    {"id":"v2","name":"clip_copy.mp4","mimeType":"video/mp4","size":"4000","quotaBytesUsed":"4000","parents":["folderB"],"md5Checksum":"md5vid"}
                  ]
                }
                """.trimIndent(),
            ),
        )
        // Page 2
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "files": [
                    {"id":"p1","name":"photo.jpg","mimeType":"image/jpeg","size":"1000","quotaBytesUsed":"1000","parents":["folderA"],"md5Checksum":"md5img"},
                    {"id":"d1","name":"spec.pdf","mimeType":"application/pdf","size":"500","quotaBytesUsed":"500","parents":["root"],"md5Checksum":"md5pdf"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val client = GoogleDriveApiClient(
            httpClient = OkHttpClient(),
            tokenProvider = { "tok" },
            telemetryRepository = TelemetryRepository(),
            apiBaseUrl = server.url("").toString().trimEnd('/'),
            uploadBaseUrl = server.url("").toString().trimEnd('/'),
        )

        val breakdown = StorageAnalyzer(client, clock = { 5000L }).analyze()

        assertEquals(4, breakdown.totalFilesScanned)
        assertEquals(9500L, breakdown.totalBytesScanned)
        assertEquals(88_000L, breakdown.quota.freeBytes)
        assertEquals(2_000L, breakdown.quota.otherServicesBytes)

        val videos = breakdown.categories.first { it.category == FileCategory.VIDEOS }
        assertEquals(8000L, videos.totalBytes)
        assertEquals(2, videos.fileCount)
        assertTrue(breakdown.categories.any { it.category == FileCategory.TRASH && it.totalBytes == 500L })

        // Verify duplicate detection
        assertEquals(1, breakdown.duplicateGroups.size)
        assertEquals(4000L, breakdown.totalReclaimableFromDuplicatesBytes)

        // Verify folder aggregation terminated cleanly despite cycle and aggregated both folders
        assertEquals(2, breakdown.topFolders.size)
        assertEquals(9000L, breakdown.topFolders.first().totalBytes)

        // Verify PGP-encrypted files keep underlying media/document categories seamlessly
        assertEquals(FileCategory.VIDEOS, StorageAnalyzer.classifyMimeType("application/pgp-encrypted", "clip.mp4.pgp"))
        assertEquals(FileCategory.DOCUMENTS, StorageAnalyzer.classifyMimeType("application/pgp-encrypted", "notes.pdf.pgp"))
        assertEquals(FileCategory.IMAGES, StorageAnalyzer.classifyMimeType("application/pgp-encrypted", "photo.jpg.gpg"))
        assertEquals(FileCategory.ARCHIVES, StorageAnalyzer.classifyMimeType("application/pgp-encrypted", "backup.tar.gz.pgp"))
    }
}
