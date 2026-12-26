package org.libredrive.app.data.transfer

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.libredrive.app.data.drive.GoogleDriveApiClient
import org.libredrive.app.data.local.LocalStorageGateway
import org.libredrive.app.data.pgp.PgpKeyRepository
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.data.settings.SettingsRepository
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.LocalRoot
import org.libredrive.app.domain.model.LocalRootType
import org.libredrive.app.domain.model.OAuthClientCredentials
import org.libredrive.app.domain.model.PgpStoredKeyMaterial
import org.libredrive.app.domain.model.TokenBundle
import org.libredrive.app.domain.model.TransferOperation
import org.libredrive.app.domain.model.TransferStatus
import org.libredrive.app.security.SecureCredentialStorage
import org.libredrive.app.security.pgp.PgpCryptoEngine
import org.libredrive.app.security.pgp.PgpFileNaming
import org.libredrive.app.security.pgp.TestPgpKeyBundle
import org.libredrive.app.security.pgp.TestPgpKeyFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

private class PgpInMemoryCredStore : SecureCredentialStorage {
    var pgp: PgpStoredKeyMaterial? = null
    override val isHardwareBacked: Boolean = false
    override suspend fun saveCredentials(credentials: OAuthClientCredentials) = Unit
    override suspend fun loadCredentials(): OAuthClientCredentials? = null
    override suspend fun saveTokenBundle(bundle: TokenBundle) = Unit
    override suspend fun loadTokenBundle(): TokenBundle? = null
    override suspend fun savePgpMaterial(material: PgpStoredKeyMaterial) { pgp = material }
    override suspend fun loadPgpMaterial(): PgpStoredKeyMaterial? = pgp
    override suspend fun clearPgpMaterial() { pgp = null }
    override suspend fun clearTokens() = Unit
    override suspend fun wipeAll() { pgp = null }
}

private class PgpTempLocalGateway(private val rootDir: File) : LocalStorageGateway {
    override suspend fun getRoots(savedSafTreeUris: Set<String>): List<LocalRoot> =
        listOf(LocalRoot(rootDir.absolutePath, "Temp", LocalRootType.APP_WORKSPACE, rootDir.absolutePath))

    override suspend fun listChildren(itemOrRootId: String, rootType: LocalRootType): List<LocalFileItem> =
        File(itemOrRootId).listFiles().orEmpty().map { it.toItem() }

    override suspend fun openInputStream(item: LocalFileItem): InputStream = FileInputStream(File(item.id))

    override suspend fun createFile(parent: LocalFileItem, name: String, mimeType: String): LocalFileItem {
        val f = File(parent.id, name)
        f.parentFile?.mkdirs()
        f.createNewFile()
        return f.toItem(mimeType)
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
        return dst.toItem(item.mimeType)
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

    private fun File.toItem(mime: String = "application/octet-stream") = LocalFileItem(
        id = absolutePath,
        name = name,
        isDirectory = isDirectory,
        sizeBytes = if (isDirectory) 0L else length(),
        lastModifiedMillis = lastModified(),
        mimeType = mime,
        pathDisplay = absolutePath,
        rootType = LocalRootType.APP_WORKSPACE,
    )
}

class TransferManagerPgpTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var stagingDir: File
    private lateinit var dataStoreDir: File
    private lateinit var keyBundle: TestPgpKeyBundle
    private lateinit var engine: PgpCryptoEngine
    private lateinit var pgpRepo: PgpKeyRepository
    private lateinit var localGateway: PgpTempLocalGateway
    private lateinit var driveClient: GoogleDriveApiClient

    @Before
    fun setUp() = runBlocking {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("libredrive_pgp_local_").toFile()
        stagingDir = Files.createTempDirectory("libredrive_pgp_stage_").toFile()
        dataStoreDir = Files.createTempDirectory("libredrive_pgp_ds_").toFile()
        keyBundle = TestPgpKeyFactory.generateRsaKeyPair()
        engine = PgpCryptoEngine()

        val ds = PreferenceDataStoreFactory.create(
            produceFile = { File(dataStoreDir, "test_prefs.preferences_pb") },
        )
        val settingsRepo = SettingsRepository(ds)
        pgpRepo = PgpKeyRepository(PgpInMemoryCredStore(), settingsRepo, engine)
        pgpRepo.importPublicKey(keyBundle.publicKeyArmored.toByteArray(Charsets.UTF_8)).getOrThrow()

        localGateway = PgpTempLocalGateway(tempDir)
        driveClient = GoogleDriveApiClient(
            httpClient = OkHttpClient(),
            tokenProvider = { "tok" },
            telemetryRepository = TelemetryRepository(),
            apiBaseUrl = server.url("").toString().trimEnd('/'),
            uploadBaseUrl = server.url("").toString().trimEnd('/'),
            retryDelayMsProvider = { 0L },
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
        stagingDir.deleteRecursively()
        dataStoreDir.deleteRecursively()
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun decrypt(cipherBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        engine.decryptStream(
            ByteArrayInputStream(cipherBytes),
            out,
            keyBundle.secretKeyArmored,
            keyBundle.passphrase.toCharArray(),
        )
        return out.toByteArray()
    }

    private fun makeManager(settings: AppSettings): TransferManager = TransferManager(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        driveClient = driveClient,
        localStorage = localGateway,
        settingsProvider = { settings },
        pgpKeyRepository = pgpRepo,
        pgpCryptoEngine = engine,
        stagingDirProvider = { stagingDir },
    )

    @Test
    fun copyLocalPlaintextToDrive_encryptsInTransit_cleansStaging_andPreservesLocal() = runBlocking {
        val plaintext = "Top secret LibreDrive PGP payload 12345!".toByteArray(Charsets.UTF_8)
        val localFile = File(tempDir, "secret.txt").apply { writeBytes(plaintext) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/pgp-copy").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"pgp1","name":"secret.txt.pgp","mimeType":"application/pgp-encrypted","size":"1"}""",
            ),
        )

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptInTransit = true))
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.COPY)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        assertTrue(finished.isPgpProtected)
        assertTrue("Copy must preserve local file", localFile.exists())
        assertTrue("Staging directory MUST be cleaned up", stagingDir.listFiles().orEmpty().isEmpty())

        val initReq = server.takeRequest()
        assertTrue(initReq.body.readUtf8().contains("secret.txt.pgp"))
        val uploadReq = server.takeRequest()
        val wireBytes = uploadReq.body.readByteArray()
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(wireBytes))
        assertFalse(String(wireBytes, Charsets.ISO_8859_1).contains("Top secret LibreDrive"))
        assertArrayEquals(plaintext, decrypt(wireBytes))
    }

    @Test
    fun safeMoveLocalToDrive_withPgp_preservesLocalOnCiphertextMd5Mismatch() = runBlocking {
        val plaintext = "Keep me if Drive MD5 mismatches!".toByteArray(Charsets.UTF_8)
        val localFile = File(tempDir, "important.doc").apply { writeBytes(plaintext) }
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/pgp-move-fail").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"pgp2","name":"important.doc.pgp","mimeType":"application/pgp-encrypted","size":"999999","md5Checksum":"00000000000000000000000000000000"}""",
            ),
        )

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptInTransit = true, verifyChecksumOnMove = true))
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.FAILED, finished.status)
        assertTrue("Local file MUST be preserved on mismatch", localFile.exists())
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun alreadyEncryptedPgpFile_uploadsWithoutDoubleEncryption() = runBlocking {
        val plaintext = "Already encrypted once!".toByteArray(Charsets.UTF_8)
        val preEncryptedOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream(plaintext), preEncryptedOut, keyBundle.publicKeyArmored)
        val preCipher = preEncryptedOut.toByteArray()

        File(tempDir, "vault.txt.pgp").writeBytes(preCipher)
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/already-pgp").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"pgp3","name":"vault.txt.pgp","mimeType":"application/pgp-encrypted","size":"${preCipher.size}","md5Checksum":"${md5Hex(preCipher)}"}""",
            ),
        )

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptInTransit = true))
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.MOVE)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        server.takeRequest() // init
        val wireBytes = server.takeRequest().body.readByteArray()
        assertArrayEquals("Must NOT double-encrypt", preCipher, wireBytes)
        assertArrayEquals(plaintext, decrypt(wireBytes))
        assertFalse(File(tempDir, "vault.txt.pgp").exists())
    }

    @Test
    fun downloadUnencryptedDriveFile_withDiskPgpOn_writesOnlyCiphertextAndVerifiesMove() = runBlocking {
        val plaintext = "Plaintext in cloud, encrypted immediately on local disk!".toByteArray(Charsets.UTF_8)
        val driveFile = DriveFile(
            id = "cloud_plain_1",
            name = "diary.txt",
            mimeType = "text/plain",
            sizeBytes = plaintext.size.toLong(),
            quotaBytesUsed = plaintext.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = md5Hex(plaintext),
            trashed = false,
            starred = false,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(String(plaintext, Charsets.UTF_8)))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"cloud_plain_1","trashed":true}"""))

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptDiskWrites = true, trashOnDriveMove = true))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.MOVE)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        val written = File(tempDir, "diary.txt.pgp")
        assertTrue("Encrypted .pgp file must be written", written.exists())
        assertFalse("Plaintext file must NEVER be written", File(tempDir, "diary.txt").exists())
        val diskBytes = written.readBytes()
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(diskBytes))
        assertFalse(String(diskBytes, Charsets.ISO_8859_1).contains("Plaintext in cloud"))
        assertArrayEquals(plaintext, decrypt(diskBytes))
        assertEquals(2, server.requestCount) // GET + PATCH trashed
    }

    @Test
    fun downloadUnencryptedDriveFile_withDiskPgpOn_cleansUpOnMd5Mismatch() = runBlocking {
        val plaintext = "Corrupted download check".toByteArray(Charsets.UTF_8)
        val driveFile = DriveFile(
            id = "cloud_bad_md5",
            name = "bad.txt",
            mimeType = "text/plain",
            sizeBytes = plaintext.size.toLong(),
            quotaBytesUsed = plaintext.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = "11111111111111111111111111111111",
            trashed = false,
            starred = false,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(String(plaintext, Charsets.UTF_8)))

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptDiskWrites = true))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.MOVE)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.FAILED, finished.status)
        assertFalse("Mismatched .pgp output MUST be deleted", File(tempDir, "bad.txt.pgp").exists())
        assertEquals("Drive file MUST NOT be trashed on mismatch", 1, server.requestCount)
    }

    @Test
    fun downloadPgpDriveFile_withDiskPgpOffAndSecretKeyUnlocked_seamlesslyDecrypts() = runBlocking {
        pgpRepo.importSecretKey(
            rawBytes = keyBundle.secretKeyArmored.toByteArray(Charsets.UTF_8),
            passphrase = keyBundle.passphrase.toCharArray(),
            rememberPassphraseInKeystore = false,
        ).getOrThrow()

        val plaintext = "Seamlessly decrypted after Drive download!".toByteArray(Charsets.UTF_8)
        val cipherOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream(plaintext), cipherOut, keyBundle.publicKeyArmored)
        val cipherBytes = cipherOut.toByteArray()

        val driveFile = DriveFile(
            id = "cloud_pgp_9",
            name = "report.txt.pgp",
            mimeType = PgpFileNaming.PGP_MIME_TYPE,
            sizeBytes = cipherBytes.size.toLong(),
            quotaBytesUsed = cipherBytes.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = md5Hex(cipherBytes),
            trashed = false,
            starred = false,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(cipherBytes)))

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptDiskWrites = false))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.COPY)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        val decryptedFile = File(tempDir, "report.txt")
        assertTrue(decryptedFile.exists())
        assertArrayEquals(plaintext, decryptedFile.readBytes())
        assertTrue(stagingDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun localEncryptInPlaceAndDecryptCopy_roundTrip() = runBlocking {
        pgpRepo.importSecretKey(
            rawBytes = keyBundle.secretKeyArmored.toByteArray(Charsets.UTF_8),
            passphrase = keyBundle.passphrase.toCharArray(),
            rememberPassphraseInKeystore = false,
        ).getOrThrow()

        val plaintext = "On-disk local PGP protection test!".toByteArray(Charsets.UTF_8)
        File(tempDir, "note.txt").writeBytes(plaintext)
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()
        val manager = makeManager(AppSettings(pgpEnabled = true))

        val encryptedItem = manager.encryptLocalFileInPlace(localGateway.getAppWorkspaceRoot(), item, deletePlaintextAfterVerify = true).getOrThrow()
        assertEquals("note.txt.pgp", encryptedItem.name)
        assertFalse(File(tempDir, "note.txt").exists())
        assertTrue(PgpFileNaming.looksLikeOpenPgpStream(File(encryptedItem.id).readBytes()))

        val decryptedItem = manager.decryptLocalFileCopy(localGateway.getAppWorkspaceRoot(), encryptedItem).getOrThrow()
        assertEquals("note.txt", decryptedItem.name)
        assertArrayEquals(plaintext, File(decryptedItem.id).readBytes())
    }

    @Test
    fun copyUtf8AccentedFile_startingWith0xC3_isStillEncryptedInTransit() = runBlocking {
        val plaintext = "Équipe confidentielle: budget secret".toByteArray(Charsets.UTF_8)
        assertEquals(0xC3.toByte(), plaintext[0])
        File(tempDir, "memo.txt").writeBytes(plaintext)
        val item = localGateway.listChildren(tempDir.absolutePath, LocalRootType.APP_WORKSPACE).first()

        val sessionUrl = server.url("/upload/utf8-accent").toString()
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", sessionUrl))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":"pgp_utf8","name":"memo.txt.pgp","mimeType":"application/pgp-encrypted","size":"1"}""",
            ),
        )

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptInTransit = true))
        val taskId = manager.enqueueLocalToDrive(item, "root", TransferOperation.COPY)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        assertTrue(finished.isPgpProtected)
        val initReq = server.takeRequest()
        assertTrue(initReq.body.readUtf8().contains("memo.txt.pgp"))
        val wireBytes = server.takeRequest().body.readByteArray()
        assertTrue("Wire payload must be OpenPGP ciphertext", PgpFileNaming.looksLikeOpenPgpStream(wireBytes))
        assertFalse(String(wireBytes, Charsets.UTF_8).contains("confidentielle"))
        assertArrayEquals(plaintext, decrypt(wireBytes))
    }

    @Test
    fun downloadPgpDriveFile_whenSecretKeyLockedAndDiskPgpOff_keepsCiphertextWithoutFailing() = runBlocking {
        pgpRepo.importSecretKey(
            rawBytes = keyBundle.secretKeyArmored.toByteArray(Charsets.UTF_8),
            passphrase = keyBundle.passphrase.toCharArray(),
            rememberPassphraseInKeystore = false,
        ).getOrThrow()
        pgpRepo.lockSessionPassphrase()
        assertFalse(pgpRepo.state.value.isReadyToDecrypt)

        val plaintext = "Locked key fallback check".toByteArray(Charsets.UTF_8)
        val cipherOut = ByteArrayOutputStream()
        engine.encryptStream(ByteArrayInputStream(plaintext), cipherOut, keyBundle.publicKeyArmored)
        val cipherBytes = cipherOut.toByteArray()

        val driveFile = DriveFile(
            id = "cloud_pgp_locked",
            name = "vault.txt.pgp",
            mimeType = PgpFileNaming.PGP_MIME_TYPE,
            sizeBytes = cipherBytes.size.toLong(),
            quotaBytesUsed = cipherBytes.size.toLong(),
            modifiedTimeEpochMs = 0L,
            parents = listOf("root"),
            md5Checksum = md5Hex(cipherBytes),
            trashed = false,
            starred = false,
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(cipherBytes)))

        val manager = makeManager(AppSettings(pgpEnabled = true, pgpEncryptDiskWrites = false))
        val taskId = manager.enqueueDriveToLocal(driveFile, localGateway.getAppWorkspaceRoot(), TransferOperation.COPY)
        val finished = manager.tasks.first { l -> l.any { it.id == taskId && it.status.isTerminal } }.first { it.id == taskId }

        assertEquals(TransferStatus.COMPLETED, finished.status)
        val downloaded = File(tempDir, "vault.txt.pgp")
        assertTrue("Ciphertext file should be downloaded intact when secret key is locked", downloaded.exists())
        assertFalse(File(tempDir, "vault.txt").exists())
        assertArrayEquals(cipherBytes, downloaded.readBytes())
    }

    @Test
    fun forgetStoredPassphrase_clearsStoredPassphraseAndLocksSecretKey() = runBlocking {
        pgpRepo.importSecretKey(
            rawBytes = keyBundle.secretKeyArmored.toByteArray(Charsets.UTF_8),
            passphrase = keyBundle.passphrase.toCharArray(),
            rememberPassphraseInKeystore = true,
        ).getOrThrow()
        assertTrue(pgpRepo.state.value.hasStoredPassphrase)
        assertTrue(pgpRepo.state.value.isReadyToDecrypt)

        pgpRepo.forgetStoredPassphrase()

        assertFalse(pgpRepo.state.value.hasStoredPassphrase)
        assertFalse(pgpRepo.state.value.hasSessionPassphrase)
        assertFalse(pgpRepo.state.value.isReadyToDecrypt)
        assertEquals(null, pgpRepo.getUnlockedSecretKeyAndPassphrase())
    }
}
