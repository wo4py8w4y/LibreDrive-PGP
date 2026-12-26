package org.libredrive.app.domain.model

const val DRIVE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
const val DRIVE_SHORTCUT_MIME_TYPE = "application/vnd.google-apps.shortcut"
const val DRIVE_ROOT_ID = "root"

data class DriveFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val quotaBytesUsed: Long,
    val modifiedTimeEpochMs: Long,
    val parents: List<String>,
    val md5Checksum: String?,
    val trashed: Boolean,
    val starred: Boolean,
    val isShared: Boolean = false,
) {
    val isFolder: Boolean get() = mimeType == DRIVE_FOLDER_MIME_TYPE
    val isGoogleWorkspaceDoc: Boolean
        get() = mimeType.startsWith("application/vnd.google-apps.") && !isFolder && mimeType != DRIVE_SHORTCUT_MIME_TYPE
    val effectiveQuotaBytes: Long get() = if (quotaBytesUsed > 0L) quotaBytesUsed else sizeBytes.coerceAtLeast(0L)
}

data class DriveUser(
    val displayName: String,
    val emailAddress: String,
)

data class StorageQuota(
    val limitBytes: Long?,
    val usageBytes: Long,
    val usageInDriveBytes: Long,
    val usageInDriveTrashBytes: Long,
) {
    val otherServicesBytes: Long
        get() = (usageBytes - usageInDriveBytes).coerceAtLeast(0L)

    val freeBytes: Long?
        get() = limitBytes?.let { (it - usageBytes).coerceAtLeast(0L) }

    val usedFraction: Float
        get() {
            val limit = limitBytes ?: return 0f
            if (limit <= 0L) return 0f
            return (usageBytes.toDouble() / limit.toDouble()).toFloat().coerceIn(0f, 1f)
        }
}

data class DriveAbout(
    val user: DriveUser,
    val quota: StorageQuota,
)

data class DriveFileListPage(
    val files: List<DriveFile>,
    val nextPageToken: String?,
)

enum class FileCategory(val displayName: String) {
    VIDEOS("Videos"),
    IMAGES("Images"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    OTHER("Other"),
    TRASH("Trash"),
}

data class CategoryUsage(
    val category: FileCategory,
    val totalBytes: Long,
    val fileCount: Int,
    val percentageOfTotal: Float,
)

data class FolderUsage(
    val folderId: String,
    val folderName: String,
    val totalBytes: Long,
    val fileCount: Int,
)

data class DuplicateGroup(
    val md5Checksum: String,
    val fileSizeBytes: Long,
    val files: List<DriveFile>,
) {
    val reclaimableBytes: Long
        get() = if (files.size > 1) fileSizeBytes * (files.size - 1) else 0L
}

data class StorageBreakdown(
    val quota: StorageQuota,
    val categories: List<CategoryUsage>,
    val topLargestFiles: List<DriveFile>,
    val topFolders: List<FolderUsage>,
    val duplicateGroups: List<DuplicateGroup>,
    val totalFilesScanned: Int,
    val totalBytesScanned: Long,
    val scanLimitReached: Boolean,
    val analyzedAtEpochMs: Long,
) {
    val totalReclaimableFromDuplicatesBytes: Long
        get() = duplicateGroups.sumOf { it.reclaimableBytes }
}

enum class SortField(val displayName: String, val driveOrderByField: String) {
    NAME("Name", "name"),
    MODIFIED_TIME("Modified", "modifiedTime"),
    SIZE("Size", "quotaBytesUsed"),
}

enum class SortDirection(val displayName: String) {
    ASCENDING("Asc"),
    DESCENDING("Desc"),
}

data class BreadcrumbSegment(
    val id: String,
    val label: String,
)
