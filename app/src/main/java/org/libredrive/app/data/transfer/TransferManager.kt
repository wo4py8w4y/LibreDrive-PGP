package org.libredrive.app.data.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.libredrive.app.data.drive.GoogleDriveApiClient
import org.libredrive.app.data.local.LocalStorageGateway
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.TransferDirection
import org.libredrive.app.domain.model.TransferOperation
import org.libredrive.app.domain.model.TransferStatus
import org.libredrive.app.domain.model.TransferTask
import java.io.IOException
import java.util.UUID

class TransferManager(
    private val scope: CoroutineScope,
    private val driveClient: GoogleDriveApiClient,
    private val localStorage: LocalStorageGateway,
    private val settingsProvider: () -> AppSettings,
    private val isMeteredNetworkProvider: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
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
        val initialTask = TransferTask(
            id = taskId,
            fileName = item.name,
            direction = TransferDirection.LOCAL_TO_DRIVE,
            operation = operation,
            totalBytes = item.sizeBytes,
            bytesTransferred = 0L,
            currentBytesPerSec = 0L,
            status = TransferStatus.QUEUED,
            startedAtMs = now,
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
        val initialTask = TransferTask(
            id = taskId,
            fileName = driveFile.name,
            direction = TransferDirection.DRIVE_TO_LOCAL,
            operation = operation,
            totalBytes = driveFile.sizeBytes,
            bytesTransferred = 0L,
            currentBytesPerSec = 0L,
            status = TransferStatus.QUEUED,
            startedAtMs = now,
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
        val localSize = localStorage.fileSize(item)
        val startedMs = clock()
        updateTask(taskId) {
            it.copy(
                fileName = item.name,
                status = TransferStatus.RUNNING,
                totalBytes = localSize,
                bytesTransferred = 0L,
            )
        }

        val uploadResult = driveClient.uploadFileResumable(
            name = item.name,
            mimeType = item.mimeType,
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
            updateTask(taskId) { it.copy(status = TransferStatus.VERIFYING, currentBytesPerSec = 0L) }
            val remote = uploadResult.remoteFile
            if (remote.id.isBlank()) {
                throw IOException("Move aborted: Google Drive did not return a file ID. Local file preserved.")
            }
            if (remote.sizeBytes != localSize) {
                throw IOException(
                    "Move aborted: size mismatch (local=$localSize bytes, Drive=${remote.sizeBytes} bytes). Local file preserved.",
                )
            }
            if (settings.verifyChecksumOnMove && !remote.md5Checksum.isNullOrBlank()) {
                if (!remote.md5Checksum.equals(uploadResult.localMd5Hex, ignoreCase = true)) {
                    throw IOException(
                        "Move aborted: MD5 checksum mismatch between local file and Google Drive copy. Local file preserved.",
                    )
                }
            }
            val deleted = localStorage.delete(item)
            if (!deleted) {
                throw IOException("Uploaded & verified on Drive, but could not remove local source '${item.name}'.")
            }
        }
        return true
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
        val targetName = if (exportExt != null && !driveFile.name.endsWith(exportExt, ignoreCase = true)) {
            "${driveFile.name}$exportExt"
        } else {
            driveFile.name
        }
        val targetMime = exportMime ?: driveFile.mimeType
        val startedMs = clock()

        updateTask(taskId) {
            it.copy(
                fileName = targetName,
                status = TransferStatus.RUNNING,
                totalBytes = driveFile.sizeBytes,
                bytesTransferred = 0L,
            )
        }

        val localTarget = localStorage.createFile(targetLocalDir, targetName, targetMime)
        val downloadResult = try {
            driveClient.downloadFile(
                file = driveFile,
                outputStreamProvider = { localStorage.openOutputStream(localTarget) },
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
            updateTask(taskId) { it.copy(status = TransferStatus.VERIFYING, currentBytesPerSec = 0L) }
            if (!driveFile.isGoogleWorkspaceDoc) {
                if (driveFile.sizeBytes > 0L && downloadResult.bytesDownloaded != driveFile.sizeBytes) {
                    localStorage.delete(localTarget)
                    throw IOException(
                        "Move aborted: size mismatch (Drive=${driveFile.sizeBytes} bytes, local=${downloadResult.bytesDownloaded} bytes). Drive source preserved.",
                    )
                }
                if (settings.verifyChecksumOnMove && !driveFile.md5Checksum.isNullOrBlank()) {
                    if (!driveFile.md5Checksum.equals(downloadResult.localMd5Hex, ignoreCase = true)) {
                        localStorage.delete(localTarget)
                        throw IOException(
                            "Move aborted: MD5 checksum mismatch after download. Drive source preserved.",
                        )
                    }
                }
            }
            if (settings.trashOnDriveMove) {
                driveClient.trashFile(driveFile.id)
            } else {
                driveClient.deleteFilePermanently(driveFile.id)
            }
        }
        return true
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
            if (settings.trashOnDriveMove) {
                driveClient.trashFile(folder.id)
            } else {
                driveClient.deleteFilePermanently(folder.id)
            }
        }
        return allSucceeded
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
