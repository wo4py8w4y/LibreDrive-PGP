package org.libredrive.app.data.transfer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libredrive.app.data.drive.GoogleDriveApiClient
import org.libredrive.app.data.local.LocalStorageGateway
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.LocalRoot
import org.libredrive.app.domain.model.LocalRootType
import org.libredrive.app.domain.model.TransferOperation
import org.libredrive.app.domain.model.TransferStatus
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

private class TempFileLocalGateway(private val rootDir: File) : LocalStorageGateway {
    override suspend fun getRoots(savedSafTreeUris: Set<String>): List<LocalRoot> =
        listOf(LocalRoot(rootDir.absolutePath, "Temp", LocalRootType.APP_WORKSPACE, rootDir.absolutePath))

    override suspend fun listChildren(itemOrRootId: String, rootType: LocalRootType): List<LocalFileItem> =
        File(itemOrRootId).listFiles().orEmpty().map { it.toItem() }

    override suspend fun openInputStream(item: LocalFileItem): InputStream = FileInputStream(File(item.id))

    override suspend fun createFile(parent: LocalFileItem, name: String, mimeType: String): LocalFileItem {
        val f = File(parent.id, name)
        f.parentFile?.mkdirs()
        f.createNewFile()
        return f.toItem()
    }

    override suspend fun openOutputStream(item: LocalFileItem): OutputStream = FileOutputStream(File(item.id))

    override suspend fun createDirectory(parent: LocalFileItem, name: String): LocalFileItem {
        val d = File(parent.id, name).apply { mkdirs() }
        return d.toItem()
    }

    override suspend fun rename(item: LocalFileItem, newName: String): LocalFileItem {
        val src = File(item.id)
        val dst = File(src.parentFile, newName)
        src.renameTo(dst)
        return dst.toItem()
    }

    override suspend fun delete(item: LocalFileItem): Boolean {
        val f = File(item.id)
        return if (f.isDirectory) f.deleteRecursively() else f.delete()
    }

    override suspend fun fileSize(item: LocalFileItem): Long = File(item.id).length()
    override fun isAllFilesAccessGranted(): Boolean = false
    override fun getAppWorkspaceRoot(): LocalFileItem = rootDir.toItem()
    override fun persistSafPermission(uri: android.net.Uri) = Unit
    override fun releaseSafPermission(uri: android.net.Uri) = Unit

    private fun File.toItem() = LocalFileItem(
        id = absolutePath,
        name = name,
        isDirectory = isDirectory,
        sizeBytes = if (isDirectory) 0L else length(),
        lastModifiedMillis = lastModified(),
        mimeType = "application/octet-stream",
        pathDisplay = absolutePath,
        rootType = LocalRootType.APP_WORKSPACE,
    )
}

class TransferManagerTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var telemetry: TelemetryRepository
    private lateinit var localGateway: TempFileLocalGateway
    private lateinit var driveClient: GoogleDriveApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("libredrive_test_").toFile()
        telemetry = TelemetryRepository()
        localGateway = TempFileLocalGateway(tempDir)
        driveClient = GoogleDriveApiClient(
            httpClient = OkHttpClient(),
            tokenProvider = { "tok" },
            telemetryRepository = telemetry,
            apiBaseUrl = server.url("").toString().trimEnd('/'),
            uploadBaseUrl = server.url("").toString().trimEnd('/'),
            retryDelayMsProvider = { 0L },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun makeManager(settings: AppSettings = AppSettings()): TransferManager = TransferManager(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        driveClient = driveClient,
        localStorage = localGateway,
        settingsProvider = { settings },
    )

    @Test
    fun copyLocalToDrive_preservesLocalFileAndRecordsTelemetry() = runBlocking {
        val data = "Hello LibreDrive FOSS!".toByteArray()
        val file = File(tempDir, "hello.txt").apply { writeBytes(data) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/copy").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"d1","name":"hello.txt","mimeType":"text/plain","size":"${data.size}","md5Checksum":"${md5Hex(data)}"}""",
            ),
        )

        val manager = makeManager()
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.COPY)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        assertTrue("Copy must preserve local source file", file.exists())
        assertEquals(data.size.toLong(), telemetry.snapshot.value.totalUploadedBytes)
    }

    @Test
    fun safeMoveLocalToDrive_deletesOnlyWhenMd5Matches() = runBlocking {
        val data = "Verify me before deleting!".toByteArray()
        val file = File(tempDir, "move_ok.txt").apply { writeBytes(data) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/move-ok").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"d2","name":"move_ok.txt","mimeType":"text/plain","size":"${data.size}","md5Checksum":"${md5Hex(data)}"}""",
            ),
        )

        val manager = makeManager()
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        assertFalse("Verified move must delete local source", file.exists())
    }

    @Test
    fun safeMoveLocalToDrive_preservesLocalFileOnMd5Mismatch() = runBlocking {
        val data = "Important file!".toByteArray()
        val file = File(tempDir, "precious.txt").apply { writeBytes(data) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/move-mismatch").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"d3","name":"precious.txt","mimeType":"text/plain","size":"${data.size}","md5Checksum":"00000000000000000000000000000000"}""",
            ),
        )

        val manager = makeManager()
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.FAILED, finished.status)
        assertTrue(finished.errorMessage?.contains("checksum", ignoreCase = true) == true)
        assertTrue("Local file MUST be preserved on MD5 mismatch", file.exists())
    }

    @Test
    fun safeMoveLocalToDrive_preservesLocalFileOnNetworkError() = runBlocking {
        val data = "Do not lose me!".toByteArray()
        val file = File(tempDir, "keep.txt").apply { writeBytes(data) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":400,"message":"Bad request"}}"""))

        val manager = makeManager()
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.FAILED, finished.status)
        assertTrue("Local file MUST be preserved on upload failure", file.exists())
    }

    @Test
    fun moveDriveToLocal_verifiesMd5ThenTrashesDriveFile() = runBlocking {
        val data = "Cloud content to download".toByteArray()
        val driveFile = DriveFile(
            id = "cloud99",
            name = "cloud.txt",
            mimeType = "text/plain",
            sizeBytes = data.size.toLong(),
            quotaBytesUsed = data.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = md5Hex(data),
            trashed = false,
            starred = false,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(String(data)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"cloud99","name":"cloud.txt","mimeType":"text/plain","trashed":true}""",
            ),
        )

        val manager = makeManager(AppSettings(verifyChecksumOnMove = true, trashOnDriveMove = true))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        val localCopy = File(tempDir, "cloud.txt")
        assertTrue(localCopy.exists())
        assertEquals(String(data), localCopy.readText())
        server.takeRequest() // GET alt=media
        val trashReq = server.takeRequest()
        assertEquals("PATCH", trashReq.method)
        assertTrue(trashReq.body.readUtf8().contains("\"trashed\":true"))
    }

    @Test
    fun moveDriveToLocal_preservesDriveAndDeletesCorruptLocalOnMd5Mismatch() = runBlocking {
        val data = "Actual cloud bytes".toByteArray()
        val driveFile = DriveFile(
            id = "cloud100",
            name = "corrupt_check.txt",
            mimeType = "text/plain",
            sizeBytes = data.size.toLong(),
            quotaBytesUsed = data.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = "ffffffffffffffffffffffffffffffff",
            trashed = false,
            starred = false,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(String(data)))

        val manager = makeManager(AppSettings(verifyChecksumOnMove = true, trashOnDriveMove = true))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.FAILED, finished.status)
        assertTrue(finished.errorMessage?.contains("checksum", ignoreCase = true) == true)
        val localCopy = File(tempDir, "corrupt_check.txt")
        assertFalse("Corrupted local download MUST be deleted on MOVE mismatch", localCopy.exists())
        assertEquals("Only GET download should execute; Drive source must NOT be trashed or deleted", 1, server.requestCount)
    }

    @Test
    fun recursiveDirectoryMoveLocalToDrive_createsRemoteFolderAndDeletesSourceAfterVerification() = runBlocking {
        val nestedDir = File(tempDir, "nested_move").apply { mkdirs() }
        val fileBytes = "Nested payload!".toByteArray()
        File(nestedDir, "child.txt").writeBytes(fileBytes)
        val dirItem = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first { it.isDirectory }

        val sessionUrl = server.url("/upload/nested-child").toString()
        // 1. Create folder on Drive
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"folder42","name":"nested_move","mimeType":"application/vnd.google-apps.folder"}""",
            ),
        )
        // 2. Initiate resumable upload inside folder42
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        // 3. Complete upload with matching size and MD5
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"child42","name":"child.txt","mimeType":"application/octet-stream","size":"${fileBytes.size}","md5Checksum":"${md5Hex(fileBytes)}"}""",
            ),
        )

        val manager = makeManager(AppSettings(verifyChecksumOnMove = true))
        val taskId = manager.enqueueLocalToDrive(dirItem, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { list -> list.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        assertFalse("Source directory MUST be deleted after all children verify", nestedDir.exists())
        val folderReq = server.takeRequest()
        assertEquals("POST", folderReq.method)
        assertTrue(folderReq.body.readUtf8().contains("application/vnd.google-apps.folder"))
        val initReq = server.takeRequest()
        assertTrue(initReq.body.readUtf8().contains("folder42"))
    }
}
