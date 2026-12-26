package org.libredrive.app.data.drive

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.libredrive.app.domain.model.DriveAbout
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.DriveUser
import org.libredrive.app.domain.model.StorageQuota
import java.time.Instant

@Serializable
data class DriveFileDto(
    val id: String = "",
    val name: String = "",
    val mimeType: String = "application/octet-stream",
    val size: String? = null,
    val quotaBytesUsed: String? = null,
    val modifiedTime: String? = null,
    val parents: List<String> = emptyList(),
    val md5Checksum: String? = null,
    val trashed: Boolean = false,
    val starred: Boolean = false,
    val shared: Boolean = false,
) {
    fun toDomain(): DriveFile {
        val parsedModified = modifiedTime?.let {
            try {
                Instant.parse(it).toEpochMilli()
            } catch (_: Exception) {
                0L
            }
        } ?: 0L
        return DriveFile(
            id = id,
            name = name,
            mimeType = mimeType,
            sizeBytes = size?.toLongOrNull() ?: 0L,
            quotaBytesUsed = quotaBytesUsed?.toLongOrNull() ?: 0L,
            modifiedTimeEpochMs = parsedModified,
            parents = parents,
            md5Checksum = md5Checksum,
            trashed = trashed,
            starred = starred,
            isShared = shared,
        )
    }
}

@Serializable
data class DriveFileListDto(
    val files: List<DriveFileDto> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
data class DriveUserDto(
    val displayName: String = "",
    val emailAddress: String = "",
)

@Serializable
data class DriveStorageQuotaDto(
    val limit: String? = null,
    val usage: String? = null,
    val usageInDrive: String? = null,
    val usageInDriveTrash: String? = null,
)

@Serializable
data class DriveAboutDto(
    val user: DriveUserDto = DriveUserDto(),
    val storageQuota: DriveStorageQuotaDto = DriveStorageQuotaDto(),
) {
    fun toDomain(): DriveAbout = DriveAbout(
        user = DriveUser(
            displayName = user.displayName.ifBlank { user.emailAddress },
            emailAddress = user.emailAddress,
        ),
        quota = StorageQuota(
            limitBytes = storageQuota.limit?.toLongOrNull(),
            usageBytes = storageQuota.usage?.toLongOrNull() ?: 0L,
            usageInDriveBytes = storageQuota.usageInDrive?.toLongOrNull() ?: 0L,
            usageInDriveTrashBytes = storageQuota.usageInDriveTrash?.toLongOrNull() ?: 0L,
        ),
    )
}

@Serializable
data class DriveErrorEnvelopeDto(
    val error: DriveErrorBodyDto? = null,
)

@Serializable
data class DriveErrorBodyDto(
    val code: Int = 0,
    val message: String = "",
    val errors: List<DriveErrorDetailDto> = emptyList(),
)

@Serializable
data class DriveErrorDetailDto(
    val domain: String? = null,
    val reason: String? = null,
    val message: String? = null,
)

@Serializable
data class DriveCreateMetadataDto(
    val name: String? = null,
    val mimeType: String? = null,
    val parents: List<String>? = null,
    val trashed: Boolean? = null,
    val starred: Boolean? = null,
)

data class UploadResult(
    val remoteFile: DriveFile,
    val localMd5Hex: String,
    val bytesUploaded: Long,
)

data class DownloadResult(
    val bytesDownloaded: Long,
    val localMd5Hex: String,
    val exportedMimeType: String?,
)

@Serializable
data class DriveErrorReasonHolder(
    @SerialName("reason") val reason: String? = null,
)
