package org.libredrive.app.data.drive

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.libredrive.app.domain.model.CategoryUsage
import org.libredrive.app.domain.model.DRIVE_FOLDER_MIME_TYPE
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.DuplicateGroup
import org.libredrive.app.domain.model.FileCategory
import org.libredrive.app.domain.model.FolderUsage
import org.libredrive.app.domain.model.SortDirection
import org.libredrive.app.domain.model.SortField
import org.libredrive.app.domain.model.StorageBreakdown
import java.util.EnumMap

class StorageAnalyzer(
    private val driveClient: GoogleDriveApiClient,
    private val maxFilesToScan: Int = DEFAULT_MAX_FILES_TO_SCAN,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun analyze(
        onProgress: (scannedFiles: Int, scannedBytes: Long) -> Unit = { _, _ -> },
    ): StorageBreakdown {
        val about = driveClient.getAbout()
        val quota = about.quota

        val allFiles = mutableListOf<DriveFile>()
        val folderNames = mutableMapOf<String, String>()
        val folderParents = mutableMapOf<String, List<String>>()

        var pageToken: String? = null
        var totalBytesScanned = 0L
        var limitReached = false

        do {
            currentCoroutineContext().ensureActive()
            val page = driveClient.listFiles(
                customQuery = "'me' in owners and trashed = false",
                pageToken = pageToken,
                pageSize = 1000,
                trashed = null,
                sortField = SortField.SIZE,
                sortDirection = SortDirection.DESCENDING,
                includeFoldersFirst = false,
            )

            for (file in page.files) {
                if (allFiles.size >= maxFilesToScan) {
                    limitReached = true
                    break
                }
                allFiles.add(file)
                if (file.isFolder) {
                    folderNames[file.id] = file.name
                    folderParents[file.id] = file.parents
                } else {
                    totalBytesScanned += file.effectiveQuotaBytes
                }
            }
            onProgress(allFiles.size, totalBytesScanned)
            pageToken = if (limitReached) null else page.nextPageToken
        } while (!pageToken.isNullOrBlank())

        val categoryBytes = EnumMap<FileCategory, Long>(FileCategory::class.java)
        val categoryCounts = EnumMap<FileCategory, Int>(FileCategory::class.java)
        val folderAggregates = mutableMapOf<String, Pair<Long, Int>>()
        val filesByMd5 = mutableMapOf<String, MutableList<DriveFile>>()
        val regularFiles = mutableListOf<DriveFile>()

        for (file in allFiles) {
            if (file.isFolder) continue
            val bytes = file.effectiveQuotaBytes
            regularFiles.add(file)

            val category = classifyMimeType(file.mimeType, file.name)
            categoryBytes[category] = (categoryBytes[category] ?: 0L) + bytes
            categoryCounts[category] = (categoryCounts[category] ?: 0) + 1

            // Walk ancestor folders with cycle protection
            val visited = mutableSetOf<String>()
            val queue = ArrayDeque<String>()
            file.parents.forEach { queue.add(it) }
            while (queue.isNotEmpty()) {
                val ancestorId = queue.removeFirst()
                if (!visited.add(ancestorId)) continue
                val existing = folderAggregates[ancestorId]
                folderAggregates[ancestorId] = if (existing == null) {
                    bytes to 1
                } else {
                    (existing.first + bytes) to (existing.second + 1)
                }
                folderParents[ancestorId]?.forEach { parent ->
                    if (parent !in visited) queue.add(parent)
                }
            }

            // Duplicate grouping by MD5 checksum for non-empty files
            val md5 = file.md5Checksum?.lowercase()?.takeIf { it.isNotBlank() }
            if (md5 != null && file.sizeBytes > 0L) {
                filesByMd5.getOrPut(md5) { mutableListOf() }.add(file)
            }
        }

        if (quota.usageInDriveTrashBytes > 0L) {
            categoryBytes[FileCategory.TRASH] = quota.usageInDriveTrashBytes
            categoryCounts[FileCategory.TRASH] = 0
        }

        val totalForPercent = categoryBytes.values.sum().coerceAtLeast(1L).toDouble()
        val categories = categoryBytes.entries
            .filter { it.value > 0L }
            .map { (cat, bytes) ->
                CategoryUsage(
                    category = cat,
                    totalBytes = bytes,
                    fileCount = categoryCounts[cat] ?: 0,
                    percentageOfTotal = (bytes.toDouble() / totalForPercent * 100.0).toFloat(),
                )
            }
            .sortedByDescending { it.totalBytes }

        val topLargestFiles = regularFiles
            .sortedByDescending { it.effectiveQuotaBytes }
            .take(TOP_LARGEST_LIMIT)

        val topFolders = folderAggregates.entries
            .filter { (id, agg) -> agg.first > 0L && folderNames.containsKey(id) }
            .map { (id, agg) ->
                FolderUsage(
                    folderId = id,
                    folderName = folderNames[id] ?: "Folder",
                    totalBytes = agg.first,
                    fileCount = agg.second,
                )
            }
            .sortedByDescending { it.totalBytes }
            .take(TOP_FOLDERS_LIMIT)

        val duplicateGroups = filesByMd5.entries
            .filter { it.value.size > 1 }
            .map { (md5, dupes) ->
                DuplicateGroup(
                    md5Checksum = md5,
                    fileSizeBytes = dupes.maxOf { it.sizeBytes },
                    files = dupes.sortedByDescending { it.modifiedTimeEpochMs },
                )
            }
            .sortedByDescending { it.reclaimableBytes }
            .take(TOP_DUPLICATES_LIMIT)

        return StorageBreakdown(
            quota = quota,
            categories = categories,
            topLargestFiles = topLargestFiles,
            topFolders = topFolders,
            duplicateGroups = duplicateGroups,
            totalFilesScanned = regularFiles.size,
            totalBytesScanned = totalBytesScanned,
            scanLimitReached = limitReached,
            analyzedAtEpochMs = clock(),
        )
    }

    companion object {
        const val DEFAULT_MAX_FILES_TO_SCAN = 50_000
        private const val TOP_LARGEST_LIMIT = 15
        private const val TOP_FOLDERS_LIMIT = 10
        private const val TOP_DUPLICATES_LIMIT = 20

        fun classifyMimeType(mimeType: String, fileName: String = ""): FileCategory {
            if (mimeType == DRIVE_FOLDER_MIME_TYPE) return FileCategory.OTHER
            val effectiveName = org.libredrive.app.security.pgp.PgpFileNaming.underlyingFileNameForIconAndCategory(fileName)
            val isPgpMime = org.libredrive.app.security.pgp.PgpFileNaming.isPgpMimeType(mimeType)
            val lowerMime = if (isPgpMime) "" else mimeType.lowercase()
            val ext = effectiveName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
            return when {
                lowerMime.startsWith("video/") || ext in VIDEO_EXTENSIONS -> FileCategory.VIDEOS
                lowerMime.startsWith("image/") || ext in IMAGE_EXTENSIONS -> FileCategory.IMAGES
                lowerMime.startsWith("audio/") || ext in AUDIO_EXTENSIONS -> FileCategory.AUDIO
                lowerMime.contains("zip") ||
                    lowerMime.contains("tar") ||
                    lowerMime.contains("gzip") ||
                    lowerMime.contains("7z") ||
                    lowerMime.contains("rar") ||
                    lowerMime.contains("compressed") ||
                    ext in ARCHIVE_EXTENSIONS -> FileCategory.ARCHIVES
                lowerMime.startsWith("application/vnd.google-apps.") ||
                    lowerMime == "application/pdf" ||
                    lowerMime.startsWith("text/") ||
                    lowerMime.contains("document") ||
                    lowerMime.contains("spreadsheet") ||
                    lowerMime.contains("presentation") ||
                    lowerMime.contains("msword") ||
                    lowerMime.contains("excel") ||
                    lowerMime.contains("powerpoint") ||
                    ext in DOCUMENT_EXTENSIONS -> FileCategory.DOCUMENTS
                else -> FileCategory.OTHER
            }
        }

        private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "mov", "avi", "webm", "wmv", "flv", "m4v", "3gp")
        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "heic", "heif", "raw", "tiff")
        private val AUDIO_EXTENSIONS = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma")
        private val ARCHIVE_EXTENSIONS = setOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "iso")
        private val DOCUMENT_EXTENSIONS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "odt", "ods", "odp", "txt", "md", "csv", "rtf", "json", "xml",
        )
    }
}
