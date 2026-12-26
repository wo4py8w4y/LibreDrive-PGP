package org.libredrive.app.data.drive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.data.telemetry.TelemetryRepository
import org.libredrive.app.domain.model.DRIVE_FOLDER_MIME_TYPE
import org.libredrive.app.domain.model.DriveAbout
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.DriveFileListPage
import org.libredrive.app.domain.model.SortDirection
import org.libredrive.app.domain.model.SortField
import org.libredrive.app.domain.model.TransferDirection
import org.libredrive.app.domain.util.DriveQuerySanitizer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.math.min
import kotlin.random.Random

class DriveApiException(
    val statusCode: Int,
    override val message: String,
    val reason: String? = null,
) : IOException(message)

class GoogleDriveApiClient(
    private val httpClient: OkHttpClient,
    private val tokenProvider: suspend (forceRefresh: Boolean) -> String,
    private val telemetryRepository: TelemetryRepository,
    private val apiBaseUrl: String = DEFAULT_API_BASE_URL,
    private val uploadBaseUrl: String = DEFAULT_UPLOAD_BASE_URL,
    private val retryDelayMsProvider: (attempt: Int) -> Long = { attempt ->
        val base = (400L shl attempt).coerceAtMost(8_000L)
        base + Random.nextLong(0L, 250L)
    },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

    suspend fun getAbout(): DriveAbout {
        val url = "$apiBaseUrl/drive/v3/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", ABOUT_FIELDS)
            .build()
        val body = executeWithAuthAndRetry(method = "GET", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveAboutDto>(body).toDomain()
    }

    suspend fun listFiles(
        parentId: String? = null,
        searchQuery: String? = null,
        customQuery: String? = null,
        pageToken: String? = null,
        pageSize: Int = 100,
        trashed: Boolean? = false,
        sortField: SortField = SortField.NAME,
        sortDirection: SortDirection = SortDirection.ASCENDING,
        includeFoldersFirst: Boolean = true,
    ): DriveFileListPage {
        val qParts = mutableListOf<String>()
        if (!customQuery.isNullOrBlank()) {
            qParts.add(customQuery)
        } else {
            if (!parentId.isNullOrBlank()) {
                val escapedParent = DriveQuerySanitizer.escapeQueryLiteral(parentId)
                qParts.add("'$escapedParent' in parents")
            }
            if (!searchQuery.isNullOrBlank()) {
                val escapedSearch = DriveQuerySanitizer.escapeQueryLiteral(searchQuery.trim())
                qParts.add("name contains '$escapedSearch'")
            }
            if (trashed != null) {
                qParts.add("trashed = $trashed")
            }
        }

        val dir = if (sortDirection == SortDirection.ASCENDING) "" else " desc"
        val orderBy = if (includeFoldersFirst) {
            "folder,${sortField.driveOrderByField}$dir"
        } else {
            "${sortField.driveOrderByField}$dir"
        }

        val url = "$apiBaseUrl/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("fields", LIST_FIELDS)
            .addQueryParameter("pageSize", pageSize.coerceIn(1, 1000).toString())
            .addQueryParameter("orderBy", orderBy)
            .addQueryParameter("supportsAllDrives", "true")
            .addQueryParameter("includeItemsFromAllDrives", "true")
            .apply {
                if (qParts.isNotEmpty()) {
                    addQueryParameter("q", qParts.joinToString(" and "))
                }
                if (!pageToken.isNullOrBlank()) {
                    addQueryParameter("pageToken", pageToken)
                }
            }
            .build()

        val body = executeWithAuthAndRetry(method = "GET", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer $token")
                .build()
        }
        val dto = json.decodeFromString<DriveFileListDto>(body)
        return DriveFileListPage(
            files = dto.files.map { it.toDomain() },
            nextPageToken = dto.nextPageToken,
        )
    }

    suspend fun getFileMetadata(fileId: String): DriveFile {
        val url = "$apiBaseUrl/drive/v3/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val body = executeWithAuthAndRetry(method = "GET", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveFileDto>(body).toDomain()
    }

    suspend fun createFolder(name: String, parentId: String?): DriveFile {
        val safeName = DriveQuerySanitizer.sanitizeFileName(name)
        val metadata = DriveCreateMetadataDto(
            name = safeName,
            mimeType = DRIVE_FOLDER_MIME_TYPE,
            parents = parentId?.takeIf { it.isNotBlank() }?.let { listOf(it) },
        )
        val url = "$apiBaseUrl/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val payload = json.encodeToString(metadata)
        val body = executeWithAuthAndRetry(method = "POST", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveFileDto>(body).toDomain()
    }

    suspend fun renameFile(fileId: String, newName: String): DriveFile {
        val safeName = DriveQuerySanitizer.sanitizeFileName(newName)
        val metadata = DriveCreateMetadataDto(name = safeName)
        return patchFileMetadata(fileId, metadata)
    }

    suspend fun trashFile(fileId: String): DriveFile =
        patchFileMetadata(fileId, DriveCreateMetadataDto(trashed = true))

    suspend fun restoreFile(fileId: String): DriveFile =
        patchFileMetadata(fileId, DriveCreateMetadataDto(trashed = false))

    suspend fun toggleStar(fileId: String, starred: Boolean): DriveFile =
        patchFileMetadata(fileId, DriveCreateMetadataDto(starred = starred))

    suspend fun moveFile(fileId: String, oldParentIds: List<String>, newParentId: String): DriveFile {
        val url = "$apiBaseUrl/drive/v3/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("addParents", newParentId)
            .apply {
                if (oldParentIds.isNotEmpty()) {
                    addQueryParameter("removeParents", oldParentIds.joinToString(","))
                }
            }
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val body = executeWithAuthAndRetry(method = "PATCH", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .patch("{}".toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveFileDto>(body).toDomain()
    }

    suspend fun copyFile(fileId: String, newName: String, targetParentId: String?): DriveFile {
        val safeName = DriveQuerySanitizer.sanitizeFileName(newName)
        val metadata = DriveCreateMetadataDto(
            name = safeName,
            parents = targetParentId?.takeIf { it.isNotBlank() }?.let { listOf(it) },
        )
        val url = "$apiBaseUrl/drive/v3/files/$fileId/copy".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val payload = json.encodeToString(metadata)
        val body = executeWithAuthAndRetry(method = "POST", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveFileDto>(body).toDomain()
    }

    suspend fun deleteFilePermanently(fileId: String) {
        val url = "$apiBaseUrl/drive/v3/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        executeWithAuthAndRetry(method = "DELETE", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .delete()
                .header("Authorization", "Bearer $token")
                .build()
        }
    }

    /**
     * Performs a Google Drive v3 resumable upload.
     * - Aligns chunk sizes to 256 KiB multiples (>= 262_144).
     * - Handles 0-byte files properly without Content-Range.
     * - Handles HTTP 308 Resume Incomplete with Range header offset recovery.
     * - Streams MD5 digest calculation and reports real-time upload speed to TelemetryRepository.
     */
    suspend fun uploadFileResumable(
        name: String,
        mimeType: String,
        parentId: String?,
        totalBytes: Long,
        chunkSizeBytes: Int = AppSettings.DEFAULT_CHUNK_SIZE_BYTES,
        streamProvider: suspend () -> InputStream,
        onProgress: (bytesUploaded: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): UploadResult = withContext(Dispatchers.IO) {
        val safeName = DriveQuerySanitizer.sanitizeFileName(name)
        val safeTotal = totalBytes.coerceAtLeast(0L)
        val alignedChunkSize = AppSettings.normalizeChunkSize(chunkSizeBytes)
        val contentType = mimeType.ifBlank { "application/octet-stream" }

        val sessionUri = initiateResumableSession(
            safeName = safeName,
            contentType = contentType,
            parentId = parentId,
            totalBytes = safeTotal,
        )

        val md5 = MessageDigest.getInstance("MD5")

        if (safeTotal == 0L) {
            val emptyDigest = md5.digest().toHexString()
            val finalBody = executeUploadChunk(
                sessionUri = sessionUri,
                chunkBytes = ByteArray(0),
                bufferOffset = 0,
                chunkStart = 0L,
                chunkLength = 0,
                totalBytes = 0L,
                contentType = contentType,
                onChunkBytesWritten = {},
            )
            val created = json.decodeFromString<DriveFileDto>(finalBody.body).toDomain()
            onProgress(0L, 0L)
            return@withContext UploadResult(
                remoteFile = created,
                localMd5Hex = emptyDigest,
                bytesUploaded = 0L,
            )
        }

        val buffer = ByteArray(alignedChunkSize)
        var bytesUploaded = 0L

        streamProvider().use { input ->
            while (bytesUploaded < safeTotal) {
                currentCoroutineContext().ensureActive()

                val toRead = min(alignedChunkSize.toLong(), safeTotal - bytesUploaded).toInt()
                val readCount = readFully(input, buffer, toRead)
                if (readCount <= 0) {
                    throw DriveApiException(0, "Local file ended unexpectedly before all $safeTotal bytes were read.")
                }

                md5.update(buffer, 0, readCount)
                val chunkStart = bytesUploaded
                val chunkEndExclusive = chunkStart + readCount
                var sliceOffsetInBuffer = 0
                var chunkCompleted = false
                var attempts = 0

                while (!chunkCompleted) {
                    currentCoroutineContext().ensureActive()
                    val currentStart = chunkStart + sliceOffsetInBuffer
                    val currentLen = readCount - sliceOffsetInBuffer
                    var reportedForAttempt = 0L

                    val outcome = executeUploadChunk(
                        sessionUri = sessionUri,
                        chunkBytes = buffer,
                        bufferOffset = sliceOffsetInBuffer,
                        chunkStart = currentStart,
                        chunkLength = currentLen,
                        totalBytes = safeTotal,
                        contentType = contentType,
                        onChunkBytesWritten = { delta ->
                            reportedForAttempt += delta
                            telemetryRepository.recordTransferBytes(TransferDirection.LOCAL_TO_DRIVE, delta)
                            onProgress((currentStart + reportedForAttempt).coerceAtMost(safeTotal), safeTotal)
                        },
                    )

                    when (outcome.statusCode) {
                        200, 201 -> {
                            val created = json.decodeFromString<DriveFileDto>(outcome.body).toDomain()
                            onProgress(safeTotal, safeTotal)
                            return@withContext UploadResult(
                                remoteFile = created,
                                localMd5Hex = md5.digest().toHexString(),
                                bytesUploaded = safeTotal,
                            )
                        }
                        308 -> {
                            val nextOffset = parseRangeNextOffset(outcome.rangeHeader)
                            when {
                                nextOffset >= chunkEndExclusive -> {
                                    bytesUploaded = chunkEndExclusive
                                    chunkCompleted = true
                                }
                                nextOffset in chunkStart until chunkEndExclusive -> {
                                    sliceOffsetInBuffer = (nextOffset - chunkStart).toInt()
                                    attempts++
                                    if (attempts > MAX_RETRIES) {
                                        throw DriveApiException(308, "Upload stalled repeatedly at byte $nextOffset.")
                                    }
                                    delay(retryDelayMsProvider(attempts - 1))
                                }
                                nextOffset == 0L && chunkStart == 0L -> {
                                    sliceOffsetInBuffer = 0
                                    attempts++
                                    if (attempts > MAX_RETRIES) {
                                        throw DriveApiException(308, "Upload failed to advance past byte 0.")
                                    }
                                    delay(retryDelayMsProvider(attempts - 1))
                                }
                                else -> {
                                    throw DriveApiException(
                                        308,
                                        "Server requested resume offset $nextOffset outside active chunk [$chunkStart, $chunkEndExclusive).",
                                    )
                                }
                            }
                        }
                        else -> {
                            throw DriveApiException(outcome.statusCode, "Unexpected upload status HTTP ${outcome.statusCode}.")
                        }
                    }
                }
            }
        }

        throw DriveApiException(0, "Upload stream finished without final confirmation from Google Drive.")
    }

    suspend fun downloadFile(
        file: DriveFile,
        outputStreamProvider: suspend () -> OutputStream,
        onProgress: (bytesDownloaded: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DownloadResult = withContext(Dispatchers.IO) {
        val exportTarget = exportMimeFor(file.mimeType)
        val url = if (exportTarget != null) {
            "$apiBaseUrl/drive/v3/files/${file.id}/export".toHttpUrl().newBuilder()
                .addQueryParameter("mimeType", exportTarget)
                .build()
        } else {
            "$apiBaseUrl/drive/v3/files/${file.id}".toHttpUrl().newBuilder()
                .addQueryParameter("alt", "media")
                .addQueryParameter("supportsAllDrives", "true")
                .build()
        }

        var token = tokenProvider(false)
        var didRefresh401 = false
        var attempt = 0
        var finalResult: DownloadResult? = null

        while (finalResult == null) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer $token")
                .build()

            var refreshNow = false
            var backoffNow = false

            val response = httpClient.newCall(request).execute()
            response.use { res ->
                if (res.code == 401 && !didRefresh401) {
                    didRefresh401 = true
                    refreshNow = true
                    return@use
                }
                if (isRetryableStatus(res.code) && attempt < MAX_RETRIES) {
                    backoffNow = true
                    return@use
                }
                if (!res.isSuccessful) {
                    val errorBody = res.body?.string().orEmpty()
                    throw parseDriveError(res.code, errorBody)
                }

                val body = res.body ?: throw DriveApiException(res.code, "Empty response body from Drive download.")
                val expectedTotal = if (file.sizeBytes > 0L) file.sizeBytes else body.contentLength().coerceAtLeast(0L)
                val md5 = MessageDigest.getInstance("MD5")
                var downloaded = 0L
                val buf = ByteArray(DOWNLOAD_BUFFER_BYTES)

                val outStream = outputStreamProvider()
                body.byteStream().use { input ->
                    outStream.use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            md5.update(buf, 0, n)
                            downloaded += n
                            telemetryRepository.recordTransferBytes(TransferDirection.DRIVE_TO_LOCAL, n.toLong())
                            onProgress(downloaded, expectedTotal)
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, expectedTotal)
                finalResult = DownloadResult(
                    bytesDownloaded = downloaded,
                    localMd5Hex = md5.digest().toHexString(),
                    exportedMimeType = exportTarget,
                )
            }

            if (finalResult == null) {
                if (refreshNow) {
                    token = tokenProvider(true)
                } else if (backoffNow) {
                    delay(retryDelayMsProvider(attempt))
                    attempt++
                }
            }
        }

        finalResult ?: throw DriveApiException(0, "Download terminated without a result.")
    }

    private suspend fun patchFileMetadata(fileId: String, metadata: DriveCreateMetadataDto): DriveFile {
        val url = "$apiBaseUrl/drive/v3/files/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val payload = json.encodeToString(metadata)
        val body = executeWithAuthAndRetry(method = "PATCH", url = url.toString()) { token ->
            Request.Builder()
                .url(url)
                .patch(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .build()
        }
        return json.decodeFromString<DriveFileDto>(body).toDomain()
    }

    private suspend fun initiateResumableSession(
        safeName: String,
        contentType: String,
        parentId: String?,
        totalBytes: Long,
    ): String {
        val url = "$uploadBaseUrl/upload/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", FILE_FIELDS)
            .addQueryParameter("supportsAllDrives", "true")
            .build()
        val metadataJson = json.encodeToString(
            DriveCreateMetadataDto(
                name = safeName,
                parents = parentId?.takeIf { it.isNotBlank() }?.let { listOf(it) },
            ),
        )

        var token = tokenProvider(false)
        var didRefresh401 = false
        var attempt = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            val request = Request.Builder()
                .url(url)
                .post(metadataJson.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer $token")
                .header("X-Upload-Content-Type", contentType)
                .header("X-Upload-Content-Length", totalBytes.toString())
                .build()

            var retryWithTokenRefresh = false
            var retryWithBackoff = false
            val location = withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().use { res ->
                    if (res.code == 401 && !didRefresh401) {
                        didRefresh401 = true
                        retryWithTokenRefresh = true
                        return@use null
                    }
                    if (isRetryableStatus(res.code) && attempt < MAX_RETRIES) {
                        retryWithBackoff = true
                        return@use null
                    }
                    if (!res.isSuccessful) {
                        throw parseDriveError(res.code, res.body?.string().orEmpty())
                    }
                    res.header("Location")?.takeIf { it.isNotBlank() }
                        ?: throw DriveApiException(res.code, "Google Drive did not return a resumable upload session URL.")
                }
            }

            if (location != null) return location
            if (retryWithTokenRefresh) {
                token = tokenProvider(true)
            } else if (retryWithBackoff) {
                delay(retryDelayMsProvider(attempt))
                attempt++
            }
        }
    }

    private data class ChunkOutcome(
        val statusCode: Int,
        val body: String,
        val rangeHeader: String?,
    )

    private suspend fun executeUploadChunk(
        sessionUri: String,
        chunkBytes: ByteArray,
        bufferOffset: Int,
        chunkStart: Long,
        chunkLength: Int,
        totalBytes: Long,
        contentType: String,
        onChunkBytesWritten: (Long) -> Unit,
    ): ChunkOutcome {
        var token = tokenProvider(false)
        var didRefresh401 = false
        var attempt = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            val body = ProgressRequestBody(
                data = chunkBytes,
                offset = bufferOffset,
                length = chunkLength,
                contentTypeValue = contentType.toMediaType(),
                onBytesWritten = onChunkBytesWritten,
            )
            val builder = Request.Builder()
                .url(sessionUri)
                .put(body)
                .header("Authorization", "Bearer $token")

            if (totalBytes > 0L) {
                val endInclusive = chunkStart + chunkLength - 1L
                builder.header("Content-Range", "bytes $chunkStart-$endInclusive/$totalBytes")
            }

            var retryWithTokenRefresh = false
            var retryWithBackoff = false
            val outcome = withContext(Dispatchers.IO) {
                httpClient.newCall(builder.build()).execute().use { res ->
                    if (res.code == 401 && !didRefresh401) {
                        didRefresh401 = true
                        retryWithTokenRefresh = true
                        return@use null
                    }
                    if (isRetryableStatus(res.code) && attempt < MAX_RETRIES) {
                        retryWithBackoff = true
                        return@use null
                    }
                    if (res.code in 200..299 || res.code == 308) {
                        ChunkOutcome(
                            statusCode = res.code,
                            body = res.body?.string().orEmpty(),
                            rangeHeader = res.header("Range"),
                        )
                    } else {
                        throw parseDriveError(res.code, res.body?.string().orEmpty())
                    }
                }
            }

            if (outcome != null) return outcome
            if (retryWithTokenRefresh) {
                token = tokenProvider(true)
            } else if (retryWithBackoff) {
                delay(retryDelayMsProvider(attempt))
                attempt++
            }
        }
    }

    private suspend fun executeWithAuthAndRetry(
        method: String,
        url: String,
        requestFactory: (token: String) -> Request,
    ): String {
        var token = tokenProvider(false)
        var didRefresh401 = false
        var attempt = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            var retryRefresh = false
            var retryBackoff = false
            val result = withContext(Dispatchers.IO) {
                val req = requestFactory(token)
                httpClient.newCall(req).execute().use { res ->
                    if (res.code == 401 && !didRefresh401) {
                        didRefresh401 = true
                        retryRefresh = true
                        return@use null
                    }
                    if (isRetryableStatus(res.code) && attempt < MAX_RETRIES) {
                        retryBackoff = true
                        return@use null
                    }
                    val bodyStr = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        throw parseDriveError(res.code, bodyStr)
                    }
                    bodyStr
                }
            }
            if (result != null) return result
            if (retryRefresh) {
                token = tokenProvider(true)
            } else if (retryBackoff) {
                delay(retryDelayMsProvider(attempt))
                attempt++
            } else {
                throw DriveApiException(0, "$method $url failed unexpectedly.")
            }
        }
    }

    private fun parseDriveError(statusCode: Int, rawBody: String): DriveApiException {
        val envelope = try {
            json.decodeFromString<DriveErrorEnvelopeDto>(rawBody)
        } catch (_: Exception) {
            null
        }
        val reason = envelope?.error?.errors?.firstOrNull()?.reason
        val serverMessage = envelope?.error?.message?.takeIf { it.isNotBlank() }
        val message = when (statusCode) {
            401 -> "Session expired or unauthorized. Please refresh token or sign in again."
            403 -> when (reason) {
                "storageQuotaExceeded" -> "Google Drive storage quota is full."
                "rateLimitExceeded", "userRateLimitExceeded" -> "Google Drive API rate limit reached. Try again shortly."
                "accessNotConfigured" -> "Google Drive API is not enabled in your Google Cloud project."
                else -> serverMessage ?: "Permission denied by Google Drive."
            }
            404 -> "The requested file or folder was not found on Google Drive."
            429 -> "Too many requests to Google Drive. Please wait and retry."
            else -> serverMessage ?: "Google Drive returned HTTP $statusCode."
        }
        return DriveApiException(statusCode, message, reason)
    }

    private fun isRetryableStatus(code: Int): Boolean =
        code == 429 || code == 500 || code == 502 || code == 503 || code == 504

    private fun readFully(input: InputStream, buffer: ByteArray, targetLen: Int): Int {
        var total = 0
        while (total < targetLen) {
            val read = input.read(buffer, total, targetLen - total)
            if (read == -1) break
            total += read
        }
        return total
    }

    internal fun parseRangeNextOffset(rangeHeader: String?): Long {
        if (rangeHeader.isNullOrBlank()) return 0L
        val match = RANGE_REGEX.find(rangeHeader) ?: return 0L
        val endInclusive = match.groupValues[1].toLongOrNull() ?: return 0L
        return (endInclusive + 1L).coerceAtLeast(0L)
    }

    private fun ByteArray.toHexString(): String = joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_API_BASE_URL = "https://www.googleapis.com"
        const val DEFAULT_UPLOAD_BASE_URL = "https://www.googleapis.com"

        private const val FILE_FIELDS =
            "id,name,mimeType,size,quotaBytesUsed,modifiedTime,parents,md5Checksum,trashed,starred,shared"
        private const val LIST_FIELDS = "nextPageToken,files($FILE_FIELDS)"
        private const val ABOUT_FIELDS =
            "user(displayName,emailAddress),storageQuota(limit,usage,usageInDrive,usageInDriveTrash)"

        private const val MAX_RETRIES = 3
        private const val DOWNLOAD_BUFFER_BYTES = 32 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
        private val RANGE_REGEX = Regex("""bytes=0-(\d+)""")

        fun exportMimeFor(driveMimeType: String): String? = when (driveMimeType) {
            "application/vnd.google-apps.document" -> "application/pdf"
            "application/vnd.google-apps.spreadsheet" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "application/vnd.google-apps.presentation" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "application/vnd.google-apps.drawing" -> "image/png"
            else -> null
        }

        fun exportExtensionFor(driveMimeType: String): String? = when (driveMimeType) {
            "application/vnd.google-apps.document" -> ".pdf"
            "application/vnd.google-apps.spreadsheet" -> ".xlsx"
            "application/vnd.google-apps.presentation" -> ".pptx"
            "application/vnd.google-apps.drawing" -> ".png"
            else -> null
        }
    }
}
