package org.libredrive.app.data.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.libredrive.app.data.drive.GoogleDriveApiClient
import org.libredrive.app.data.local.LocalStorageGateway
import org.libredrive.app.data.pgp.PgpKeyRepository
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.TransferDirection
import org.libredrive.app.domain.model.TransferOperation
import org.libredrive.app.domain.model.TransferStatus
import org.libredrive.app.domain.model.TransferTask
import org.libredrive.app.security.pgp.PgpCryptoEngine
import org.libredrive.app.security.pgp.PgpCryptoException
import org.libredrive.app.security.pgp.PgpFileNaming
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.Arrays
import java.util.UUID

class TransferManager(
    private val scope: CoroutineScope,
    private val driveClient: GoogleDriveApiClient,
    private val localStorage: LocalStorageGateway,
    private val settingsProvider: () -> AppSettings,
    private val isMeteredNetworkProvider: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val pgpKeyRepository: PgpKeyRepository? = null,
    private val pgpCryptoEngine: PgpCryptoEngine = PgpCryptoEngine(clock),
    private val stagingDirProvider: () -> File = {
        File(System.getProperty("java.io.tmpdir"), "libredrive_pgp_staging").apply { mkdirs() }
    },
) {
    private val _tasks = MutableStateFlow<List<TransferTask>>(emptyList())
    val tasks: StateFlow<List<TransferTask>> = _tasks.asStateFlow()

    private val activeJobs = mutableMapOf<String, Job>()

    fun enqueueLocalToDrive(
        item: LocalFileItem,
        targetDriveParentId: String,
        operation: TransferOperation,
        onComplete: () -> Unit = {},
    ): String {
        val taskId = UUID.randomUUID().toString()
        val now = clock()
        val settingsSnapshot = settingsProvider()
        val pgpPlanned = settingsSnapshot.pgpEnabled && settingsSnapshot.pgpEncryptInTransit
        val initialTask = TransferTask(
            id = taskId,
            fileName = PgpFileNaming.displayName(item.name, settingsSnapshot.pgpEnabled),
            direction = TransferDirection.LOCAL_TO_DRIVE,
            operation = operation,
            totalBytes = item.sizeBytes,
            bytesTransferred = 0L,
            currentBytesPerSec = 0L,
            status = TransferStatus.QUEUED,
            startedAtMs = now,
            isPgpProtected = pgpPlanned || PgpFileNaming.isPgpFileName(item.name),
        )
        addTask(initialTask)

        val job = scope.launch {
            try {
                checkNetworkPolicy()
                val settings = settingsProvider()
                val success = if (item.isDirectory) {
                    transferLocalDirectoryToDrive(
                        taskId = taskId,
                        dir = item,
                        targetDriveParentId = targetDriveParentId,
                        operation = operation,
                        settings = settings,
                    )
                } else {
                    transferSingleLocalFileToDrive(
                        taskId = taskId,
                        item = item,
                        targetDriveParentId = targetDriveParentId,
                        operation = operation,
                        settings = settings,
                    )
                }
                if (success) {
                    updateTask(taskId) {
                        it.copy(
                            status = TransferStatus.COMPLETED,
                            bytesTransferred = it.totalBytes,
                            currentBytesPerSec = 0L,
                            completedAtMs = clock(),
                        )
                    }
                    onComplete()
                }
            } catch (_: CancellationException) {
                updateTask(taskId) {
                    it.copy(
                        status = TransferStatus.CANCELLED,
                        currentBytesPerSec = 0L,
                        errorMessage = "Transfer cancelled. Local source was preserved.",
                        completedAtMs = clock(),
                    )
                }
            } catch (e: Exception) {
                updateTask(taskId) {
                    it.copy(
                        status = TransferStatus.FAILED,
                        currentBytesPerSec = 0L,
                        errorMessage = e.message ?: "Upload failed. Local source was preserved.",
                        completedAtMs = clock(),
                    )
                }
            } finally {
                synchronized(activeJobs) { activeJobs.remove(taskId) }
            }
        }
        synchronized(activeJobs) { activeJobs[taskId] = job }
        return taskId
    }

    fun enqueueDriveToLocal(
        driveFile: DriveFile,
        targetLocalDir: LocalFileItem,
        operation: TransferOperation,
        onComplete: () -> Unit = {},
    ): String {
        val taskId = UUID.randomUUID().toString()
        val now = clock()
        val settingsSnapshot = settingsProvider()
        val pgpPlanned = (settingsSnapshot.pgpEnabled && settingsSnapshot.pgpEncryptDiskWrites) ||
            PgpFileNaming.isPgpFile(driveFile.name, driveFile.mimeType)
        val initialTask = TransferTask(
            id = taskId,
            fileName = PgpFileNaming.displayName(driveFile.name, settingsSnapshot.pgpEnabled),
            direction = TransferDirection.DRIVE_TO_LOCAL,
            operation = operation,
            totalBytes = driveFile.sizeBytes,
            bytesTransferred = 0L,
            currentBytesPerSec = 0L,
            status = TransferStatus.QUEUED,
            startedAtMs = now,
            isPgpProtected = pgpPlanned,
        )
        addTask(initialTask)

        val job = scope.launch {
            try {
                checkNetworkPolicy()
                val settings = settingsProvider()
                val success = if (driveFile.isFolder) {
                    transferDriveFolderToLocal(
                        taskId = taskId,
                        folder = driveFile,
                        targetLocalDir = targetLocalDir,
                        operation = operation,
                        settings = settings,
                    )
                } else {
                    transferSingleDriveFileToLocal(
                        taskId = taskId,
                        driveFile = driveFile,
                        targetLocalDir = targetLocalDir,
                        operation = operation,
                        settings = settings,
                    )
                }
                if (success) {
                    updateTask(taskId) {
                        it.copy(
                            status = TransferStatus.COMPLETED,
                            bytesTransferred = it.totalBytes,
                            currentBytesPerSec = 0L,
                            completedAtMs = clock(),
                        )
                    }
                    onComplete()
                }
            } catch (_: CancellationException) {
                updateTask(taskId) {
                    it.copy(
                        status = TransferStatus.CANCELLED,
                        currentBytesPerSec = 0L,
                        errorMessage = "Download cancelled. Drive source was preserved.",
                        completedAtMs = clock(),
                    )
                }
            } catch (e: Exception) {
                updateTask(taskId) {
                    it.copy(
                        status = TransferStatus.FAILED,
                        currentBytesPerSec = 0L,
                        errorMessage = e.message ?: "Download failed. Drive source was preserved.",
                        completedAtMs = clock(),
                    )
                }
            } finally {
                synchronized(activeJobs) { activeJobs.remove(taskId) }
            }
        }
        synchronized(activeJobs) { activeJobs[taskId] = job }
        return taskId
    }

    /**
     * Encrypts an existing local plaintext file into a `.pgp` file using the user's supplied public key.
     * Verifies the output file is non-empty and has a valid OpenPGP header before deleting the plaintext source.
     */
    suspend fun encryptLocalFileInPlace(
        parentDir: LocalFileItem,
        item: LocalFileItem,
        deletePlaintextAfterVerify: Boolean = true,
    ): Result<LocalFileItem> = withContext(Dispatchers.IO) {
        if (item.isDirectory) {
            return@withContext Result.failure(IllegalArgumentException("Select a file, not a folder, to encrypt."))
        }
        if (isAlreadyPgpEncrypted(item)) {
            return@withContext Result.failure(PgpCryptoException("'${item.name}' is already PGP-encrypted."))
        }
        val publicKey = pgpKeyRepository?.getActivePublicKeyArmored()
            ?: return@withContext Result.failure(
                PgpCryptoException("PGP encryption requires a public key. Import one in Setup."),
            )

        val targetName = PgpFileNaming.encryptedName(item.name)
        val encryptedTarget = localStorage.createFile(parentDir, targetName, PgpFileNaming.PGP_MIME_TYPE)
        try {
            localStorage.openInputStream(item).use { input ->
                localStorage.openOutputStream(encryptedTarget).use { rawOut ->
                    pgpCryptoEngine.encryptStream(
                        input = input,
                        output = rawOut,
                        publicKeyArmored = publicKey,
                        embeddedFileName = item.name,
                    )
                }
            }

            val encryptedSize = localStorage.fileSize(encryptedTarget)
            val header = ByteArray(64)
            val headerRead = localStorage.openInputStream(encryptedTarget).use { it.read(header) }
            val validHeader = headerRead > 0 && PgpFileNaming.looksLikeOpenPgpStream(header.copyOf(headerRead))
            if (encryptedSize <= 0L || !validHeader) {
                localStorage.delete(encryptedTarget)
                throw PgpCryptoException("Encrypted output verification failed. Original file preserved.")
            }

            if (deletePlaintextAfterVerify) {
                localStorage.delete(item)
            }
            Result.success(encryptedTarget.copy(sizeBytes = encryptedSize))
        } catch (e: Exception) {
            localStorage.delete(encryptedTarget)
            Result.failure(e)
        }
    }

    /**
     * Decrypts a local `.pgp` file to a plaintext sibling copy using the user's supplied secret key.
     * Enforces MDC integrity verification and deletes the output file if decryption fails.
     */
    suspend fun decryptLocalFileCopy(
        parentDir: LocalFileItem,
        item: LocalFileItem,
    ): Result<LocalFileItem> = withContext(Dispatchers.IO) {
        if (item.isDirectory) {
            return@withContext Result.failure(IllegalArgumentException("Select a file, not a folder, to decrypt."))
        }
        val repo = pgpKeyRepository
        if (repo?.state?.value?.secretKeyMeta == null) {
            return@withContext Result.failure(
                PgpCryptoException("Import your PGP secret key in Setup to decrypt files."),
            )
        }
        val keyPair = repo.getUnlockedSecretKeyAndPassphrase()
            ?: return@withContext Result.failure(
                PgpCryptoException("PGP secret key is locked. Unlock it in Setup to decrypt files."),
            )

        val targetName = PgpFileNaming.decryptedName(item.name)
        val plainTarget = localStorage.createFile(parentDir, targetName, "application/octet-stream")
        try {
            localStorage.openInputStream(item).use { input ->
                localStorage.openOutputStream(plainTarget).use { output ->
                    pgpCryptoEngine.decryptStream(
                        input = input,
                        output = output,
                        secretKeyArmored = keyPair.first,
                        passphrase = keyPair.second,
                    )
                }
            }
            Result.success(plainTarget.copy(sizeBytes = localStorage.fileSize(plainTarget)))
        } catch (e: Exception) {
            localStorage.delete(plainTarget)
            Result.failure(e)
        } finally {
            keyPair.second?.let { Arrays.fill(it, '\u0000') }
        }
    }

    fun cancelTask(taskId: String) {
        val job = synchronized(activeJobs) { activeJobs[taskId] }
        job?.cancel()
    }

    fun clearFinished() {
        _tasks.update { current -> current.filter { it.status.isActive } }
    }

    private fun checkNetworkPolicy() {
        if (settingsProvider().wifiOnlyTransfers && isMeteredNetworkProvider()) {
            throw IOException("Transfer blocked by Wi-Fi only setting. Connect to Wi-Fi or disable the restriction in Setup.")
        }
    }

    private suspend fun transferSingleLocalFileToDrive(
        taskId: String,
        item: LocalFileItem,
        targetDriveParentId: String,
        operation: TransferOperation,
        settings: AppSettings,
    ): Boolean {
        val startedMs = clock()
        val shouldEncryptForTransit = settings.pgpEnabled && settings.pgpEncryptInTransit
        val alreadyEncrypted = isAlreadyPgpEncrypted(item)

        if (shouldEncryptForTransit && !alreadyEncrypted) {
            val publicKey = pgpKeyRepository?.getActivePublicKeyArmored()
                ?: throw PgpCryptoException("PGP encryption is enabled, but no public key is configured in Setup.")

            updateTask(taskId) {
                it.copy(
                    fileName = PgpFileNaming.displayName(item.name, settings.pgpEnabled),
                    status = TransferStatus.RUNNING,
                    bytesTransferred = 0L,
                    isPgpProtected = true,
                )
            }

            val stagingDir = stagingDirProvider().apply { mkdirs() }
            val stagingFile = File(stagingDir, "${UUID.randomUUID()}.pgp")
            try {
                withContext(Dispatchers.IO) {
                    localStorage.openInputStream(item).use { input ->
                        FileOutputStream(stagingFile).use { stageOut ->
                            pgpCryptoEngine.encryptStream(
                                input = input,
                                output = stageOut,
                                publicKeyArmored = publicKey,
                                embeddedFileName = item.name,
                            )
                        }
                    }
                }

                val encryptedSize = stagingFile.length()
                val uploadName = PgpFileNaming.encryptedName(item.name)
                updateTask(taskId) {
                    it.copy(totalBytes = encryptedSize, bytesTransferred = 0L)
                }

                val uploadResult = driveClient.uploadFileResumable(
                    name = uploadName,
                    mimeType = PgpFileNaming.PGP_MIME_TYPE,
                    parentId = targetDriveParentId,
                    totalBytes = encryptedSize,
                    chunkSizeBytes = settings.chunkSizeBytes,
                    streamProvider = { FileInputStream(stagingFile) },
                    onProgress = { uploaded, total ->
                        val elapsedSec = ((clock() - startedMs) / 1000.0).coerceAtLeast(0.05)
                        val speed = (uploaded / elapsedSec).toLong()
                        updateTask(taskId) {
                            it.copy(
                                bytesTransferred = uploaded,
                                totalBytes = total,
                                currentBytesPerSec = speed,
                            )
                        }
                    },
                )

                if (operation == TransferOperation.MOVE) {
                    verifyUploadedAndDeleteLocal(
                        taskId = taskId,
                        item = item,
                        expectedUploadedBytes = encryptedSize,
                        remote = uploadResult.remoteFile,
                        localMd5Hex = uploadResult.localMd5Hex,
                        verifyChecksum = settings.verifyChecksumOnMove,
                    )
                }
                return true
            } finally {
                if (stagingFile.exists()) {
                    stagingFile.delete()
                }
            }
        }

        // Plaintext upload OR already-encrypted .pgp file (never double-encrypt!)
        val localSize = localStorage.fileSize(item)
        updateTask(taskId) {
            it.copy(
                fileName = PgpFileNaming.displayName(item.name, settings.pgpEnabled),
                status = TransferStatus.RUNNING,
                totalBytes = localSize,
                bytesTransferred = 0L,
                isPgpProtected = alreadyEncrypted,
            )
        }

        val uploadMime = if (alreadyEncrypted) PgpFileNaming.PGP_MIME_TYPE else item.mimeType
        val uploadResult = driveClient.uploadFileResumable(
            name = item.name,
            mimeType = uploadMime,
            parentId = targetDriveParentId,
            totalBytes = localSize,
            chunkSizeBytes = settings.chunkSizeBytes,
            streamProvider = { localStorage.openInputStream(item) },
            onProgress = { uploaded, total ->
                val elapsedSec = ((clock() - startedMs) / 1000.0).coerceAtLeast(0.05)
                val speed = (uploaded / elapsedSec).toLong()
                updateTask(taskId) {
                    it.copy(
                        bytesTransferred = uploaded,
                        totalBytes = total,
                        currentBytesPerSec = speed,
                    )
                }
            },
        )

        if (operation == TransferOperation.MOVE) {
            verifyUploadedAndDeleteLocal(
                taskId = taskId,
                item = item,
                expectedUploadedBytes = localSize,
                remote = uploadResult.remoteFile,
                localMd5Hex = uploadResult.localMd5Hex,
                verifyChecksum = settings.verifyChecksumOnMove,
            )
        }
        return true
    }

    private suspend fun verifyUploadedAndDeleteLocal(
        taskId: String,
        item: LocalFileItem,
        expectedUploadedBytes: Long,
        remote: DriveFile,
        localMd5Hex: String,
        verifyChecksum: Boolean,
    ) {
        updateTask(taskId) { it.copy(status = TransferStatus.VERIFYING, currentBytesPerSec = 0L) }
        if (remote.id.isBlank()) {
            throw IOException("Move aborted: Google Drive did not return a file ID. Local file preserved.")
        }
        if (remote.sizeBytes != expectedUploadedBytes) {
            throw IOException(
                "Move aborted: size mismatch (uploaded=$expectedUploadedBytes bytes, Drive=${remote.sizeBytes} bytes). Local file preserved.",
            )
        }
        if (verifyChecksum && !remote.md5Checksum.isNullOrBlank()) {
            if (!remote.md5Checksum.equals(localMd5Hex, ignoreCase = true)) {
                throw IOException(
                    "Move aborted: MD5 checksum mismatch between uploaded payload and Google Drive copy. Local file preserved.",
                )
            }
        }
        val deleted = localStorage.delete(item)
        if (!deleted) {
            throw IOException("Uploaded & verified on Drive, but could not remove local source '${item.name}'.")
        }
    }

    private suspend fun transferLocalDirectoryToDrive(
        taskId: String,
        dir: LocalFileItem,
        targetDriveParentId: String,
        operation: TransferOperation,
        settings: AppSettings,
    ): Boolean {
        val remoteFolder = driveClient.createFolder(dir.name, targetDriveParentId)
        val children = localStorage.listChildren(dir.id, dir.rootType)
        var allSucceeded = true
        for (child in children) {
            val childOk = if (child.isDirectory) {
                transferLocalDirectoryToDrive(taskId, child, remoteFolder.id, operation, settings)
            } else {
                transferSingleLocalFileToDrive(taskId, child, remoteFolder.id, operation, settings)
            }
            if (!childOk) allSucceeded = false
        }
        if (operation == TransferOperation.MOVE && allSucceeded) {
            localStorage.delete(dir)
        }
        return allSucceeded
    }

    private suspend fun transferSingleDriveFileToLocal(
        taskId: String,
        driveFile: DriveFile,
        targetLocalDir: LocalFileItem,
        operation: TransferOperation,
        settings: AppSettings,
    ): Boolean {
        val exportExt = GoogleDriveApiClient.exportExtensionFor(driveFile.mimeType)
        val exportMime = GoogleDriveApiClient.exportMimeFor(driveFile.mimeType)
        val baseName = if (exportExt != null && !driveFile.name.endsWith(exportExt, ignoreCase = true)) {
            "${driveFile.name}$exportExt"
        } else {
            driveFile.name
        }
        val driveIsPgp = PgpFileNaming.isPgpFile(driveFile.name, driveFile.mimeType)
        val encryptDisk = settings.pgpEnabled && settings.pgpEncryptDiskWrites
        val startedMs = clock()

        // Case 3: Disk encryption OFF + Drive file IS PGP + secret key unlocked -> seamless decrypt to disk
        val secretPair = if (!encryptDisk && driveIsPgp) pgpKeyRepository?.getUnlockedSecretKeyAndPassphrase() else null
        if (!encryptDisk && driveIsPgp && secretPair != null) {
            val decryptedName = PgpFileNaming.decryptedName(baseName)
            updateTask(taskId) {
                it.copy(
                    fileName = decryptedName,
                    status = TransferStatus.RUNNING,
                    totalBytes = driveFile.sizeBytes,
                    bytesTransferred = 0L,
                    isPgpProtected = true,
                )
            }

            val stagingDir = stagingDirProvider().apply { mkdirs() }
            val stagingCipherFile = File(stagingDir, "${UUID.randomUUID()}.pgp")
            val localTarget = localStorage.createFile(targetLocalDir, decryptedName, "application/octet-stream")
            try {
                val downloadResult = driveClient.downloadFile(
                    file = driveFile,
                    outputStreamProvider = { FileOutputStream(stagingCipherFile) },
                    onProgress = { downloaded, total ->
                        val elapsedSec = ((clock() - startedMs) / 1000.0).coerceAtLeast(0.05)
                        val speed = (downloaded / elapsedSec).toLong()
                        updateTask(taskId) {
                            it.copy(
                                bytesTransferred = downloaded,
                                totalBytes = total.coerceAtLeast(downloaded),
                                currentBytesPerSec = speed,
                            )
                        }
                    },
                )

                verifyDownloadedPayloadOrThrow(
                    taskId = taskId,
                    driveFile = driveFile,
                    downloadedBytes = downloadResult.bytesDownloaded,
                    localMd5Hex = downloadResult.localMd5Hex,
                    settings = settings,
                    operation = operation,
                )

                withContext(Dispatchers.IO) {
                    FileInputStream(stagingCipherFile).use { cipherIn ->
                        localStorage.openOutputStream(localTarget).use { plainOut ->
                            pgpCryptoEngine.decryptStream(
                                input = cipherIn,
                                output = plainOut,
                                secretKeyArmored = secretPair.first,
                                passphrase = secretPair.second,
                            )
                        }
                    }
                }

                if (operation == TransferOperation.MOVE) {
                    removeDriveSourceAfterMove(driveFile, settings)
                }
                return true
            } catch (e: Exception) {
                localStorage.delete(localTarget)
                throw e
            } finally {
                secretPair.second?.let { Arrays.fill(it, '\u0000') }
                if (stagingCipherFile.exists()) {
                    stagingCipherFile.delete()
                }
            }
        }

        // Case 2: Disk encryption ON + Drive file is NOT PGP -> stream incoming bytes directly into PGP encryptor!
        val wrapWithPgpOnDisk = encryptDisk && !driveIsPgp
        val publicKey = if (wrapWithPgpOnDisk) {
            pgpKeyRepository?.getActivePublicKeyArmored()
                ?: throw PgpCryptoException("PGP disk encryption is enabled, but no public key is configured in Setup.")
        } else {
            null
        }

        val targetName = if (wrapWithPgpOnDisk || (encryptDisk && driveIsPgp)) {
            PgpFileNaming.encryptedName(baseName)
        } else {
            baseName
        }
        val targetMime = if (wrapWithPgpOnDisk || driveIsPgp) {
            PgpFileNaming.PGP_MIME_TYPE
        } else {
            exportMime ?: driveFile.mimeType
        }

        updateTask(taskId) {
            it.copy(
                fileName = PgpFileNaming.displayName(targetName, settings.pgpEnabled),
                status = TransferStatus.RUNNING,
                totalBytes = driveFile.sizeBytes,
                bytesTransferred = 0L,
                isPgpProtected = wrapWithPgpOnDisk || driveIsPgp,
            )
        }

        val localTarget = localStorage.createFile(targetLocalDir, targetName, targetMime)
        val downloadResult = try {
            driveClient.downloadFile(
                file = driveFile,
                outputStreamProvider = {
                    val rawOut = localStorage.openOutputStream(localTarget)
                    if (publicKey != null) {
                        pgpCryptoEngine.openEncryptingOutputStream(
                            targetOut = rawOut,
                            publicKeyArmored = publicKey,
                            embeddedFileName = baseName,
                        )
                    } else {
                        rawOut
                    }
                },
                onProgress = { downloaded, total ->
                    val elapsedSec = ((clock() - startedMs) / 1000.0).coerceAtLeast(0.05)
                    val speed = (downloaded / elapsedSec).toLong()
                    updateTask(taskId) {
                        it.copy(
                            bytesTransferred = downloaded,
                            totalBytes = total.coerceAtLeast(downloaded),
                            currentBytesPerSec = speed,
                        )
                    }
                },
            )
        } catch (e: Exception) {
            localStorage.delete(localTarget)
            throw e
        }

        if (operation == TransferOperation.MOVE) {
            try {
                verifyDownloadedPayloadOrThrow(
                    taskId = taskId,
                    driveFile = driveFile,
                    downloadedBytes = downloadResult.bytesDownloaded,
                    localMd5Hex = downloadResult.localMd5Hex,
                    settings = settings,
                    operation = operation,
                )
            } catch (e: Exception) {
                localStorage.delete(localTarget)
                throw e
            }
            removeDriveSourceAfterMove(driveFile, settings)
        }
        return true
    }

    private fun verifyDownloadedPayloadOrThrow(
        taskId: String,
        driveFile: DriveFile,
        downloadedBytes: Long,
        localMd5Hex: String,
        settings: AppSettings,
        operation: TransferOperation,
    ) {
        val prefix = if (operation == TransferOperation.MOVE) "Move aborted" else "Transfer verification failed"
        val suffix = if (operation == TransferOperation.MOVE) " Drive source preserved." else ""
        updateTask(taskId) { it.copy(status = TransferStatus.VERIFYING, currentBytesPerSec = 0L) }
        if (!driveFile.isGoogleWorkspaceDoc) {
            if (driveFile.sizeBytes > 0L && downloadedBytes != driveFile.sizeBytes) {
                throw IOException(
                    "$prefix: size mismatch (Drive=${driveFile.sizeBytes} bytes, local=$downloadedBytes bytes).$suffix",
                )
            }
            if (settings.verifyChecksumOnMove && !driveFile.md5Checksum.isNullOrBlank()) {
                if (!driveFile.md5Checksum.equals(localMd5Hex, ignoreCase = true)) {
                    throw IOException(
                        "$prefix: MD5 checksum mismatch after download.$suffix",
                    )
                }
            }
        }
    }

    private suspend fun removeDriveSourceAfterMove(driveFile: DriveFile, settings: AppSettings) {
        if (settings.trashOnDriveMove) {
            driveClient.trashFile(driveFile.id)
        } else {
            driveClient.deleteFilePermanently(driveFile.id)
        }
    }

    private suspend fun transferDriveFolderToLocal(
        taskId: String,
        folder: DriveFile,
        targetLocalDir: LocalFileItem,
        operation: TransferOperation,
        settings: AppSettings,
    ): Boolean {
        val localSubDir = localStorage.createDirectory(targetLocalDir, folder.name)
        var pageToken: String? = null
        var allSucceeded = true
        do {
            val page = driveClient.listFiles(parentId = folder.id, pageToken = pageToken, trashed = false)
            for (child in page.files) {
                val ok = if (child.isFolder) {
                    transferDriveFolderToLocal(taskId, child, localSubDir, operation, settings)
                } else {
                    transferSingleDriveFileToLocal(taskId, child, localSubDir, operation, settings)
                }
                if (!ok) allSucceeded = false
            }
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())

        if (operation == TransferOperation.MOVE && allSucceeded) {
            removeDriveSourceAfterMove(folder, settings)
        }
        return allSucceeded
    }

    private suspend fun isAlreadyPgpEncrypted(item: LocalFileItem): Boolean {
        if (PgpFileNaming.isPgpFileName(item.name) || PgpFileNaming.isPgpMimeType(item.mimeType)) {
            return true
        }
        return try {
            val header = ByteArray(64)
            val count = withContext(Dispatchers.IO) {
                localStorage.openInputStream(item).use { it.read(header) }
            }
            count > 0 && PgpFileNaming.looksLikeOpenPgpStream(header.copyOf(count))
        } catch (_: Exception) {
            false
        }
    }

    private fun addTask(task: TransferTask) {
        _tasks.update { current -> (listOf(task) + current).take(MAX_TASK_HISTORY) }
    }

    private fun updateTask(taskId: String, transform: (TransferTask) -> TransferTask) {
        _tasks.update { current ->
            current.map { if (it.id == taskId) transform(it) else it }
        }
    }

    companion object {
        private const val MAX_TASK_HISTORY = 50
    }
}
