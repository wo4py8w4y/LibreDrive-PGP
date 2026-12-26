package org.libredrive.app.data.local

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.LocalRoot
import org.libredrive.app.domain.model.LocalRootType
import org.libredrive.app.domain.util.DriveQuerySanitizer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

interface LocalStorageGateway {
    suspend fun getRoots(savedSafTreeUris: Set<String>): List<LocalRoot>
    suspend fun listChildren(itemOrRootId: String, rootType: LocalRootType): List<LocalFileItem>
    suspend fun openInputStream(item: LocalFileItem): InputStream
    suspend fun createFile(parent: LocalFileItem, name: String, mimeType: String): LocalFileItem
    suspend fun openOutputStream(item: LocalFileItem): OutputStream
    suspend fun createDirectory(parent: LocalFileItem, name: String): LocalFileItem
    suspend fun rename(item: LocalFileItem, newName: String): LocalFileItem
    suspend fun delete(item: LocalFileItem): Boolean
    suspend fun fileSize(item: LocalFileItem): Long
    fun isAllFilesAccessGranted(): Boolean
    fun getAppWorkspaceRoot(): LocalFileItem
    fun persistSafPermission(uri: Uri)
    fun releaseSafPermission(uri: Uri)
}

class LocalFileRepository(
    private val context: Context,
) : LocalStorageGateway {

    private fun appWorkspaceDir(): File {
        val base = context.getExternalFilesDir("LibreDrive") ?: File(context.filesDir, "LibreDrive")
        if (!base.exists()) {
            base.mkdirs()
        }
        return base
    }

    override fun getAppWorkspaceRoot(): LocalFileItem {
        val dir = appWorkspaceDir()
        return dir.toLocalFileItem(LocalRootType.APP_WORKSPACE)
    }

    override fun isAllFilesAccessGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            false
        }
    }

    override fun persistSafPermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            // Best effort if provider only grants read permission
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: Exception) {
                // Ignored
            }
        }
    }

    override fun releaseSafPermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            context.contentResolver.releasePersistableUriPermission(uri, flags)
        } catch (_: Exception) {
            // Ignored
        }
    }

    override suspend fun getRoots(savedSafTreeUris: Set<String>): List<LocalRoot> = withContext(Dispatchers.IO) {
        val roots = mutableListOf<LocalRoot>()
        val workspace = appWorkspaceDir()
        roots.add(
            LocalRoot(
                id = workspace.absolutePath,
                displayName = "App Workspace",
                rootType = LocalRootType.APP_WORKSPACE,
                uriOrPath = workspace.absolutePath,
            ),
        )

        if (isAllFilesAccessGranted()) {
            val external = Environment.getExternalStorageDirectory()
            if (external.exists() && external.canRead()) {
                roots.add(
                    LocalRoot(
                        id = external.absolutePath,
                        displayName = "Device Storage",
                        rootType = LocalRootType.DEVICE_STORAGE,
                        uriOrPath = external.absolutePath,
                    ),
                )
            }
        }

        for (uriString in savedSafTreeUris) {
            val uri = Uri.parse(uriString)
            val doc = DocumentFile.fromTreeUri(context, uri)
            if (doc != null && doc.exists()) {
                roots.add(
                    LocalRoot(
                        id = doc.uri.toString(),
                        displayName = doc.name?.takeIf { it.isNotBlank() } ?: "Linked Folder",
                        rootType = LocalRootType.SAF_TREE,
                        uriOrPath = uriString,
                    ),
                )
            }
        }
        roots
    }

    override suspend fun listChildren(itemOrRootId: String, rootType: LocalRootType): List<LocalFileItem> =
        withContext(Dispatchers.IO) {
            if (rootType == LocalRootType.SAF_TREE) {
                val uri = Uri.parse(itemOrRootId)
                val doc = DocumentFile.fromTreeUri(context, uri)
                    ?: DocumentFile.fromSingleUri(context, uri)
                    ?: return@withContext emptyList()
                doc.listFiles()
                    .mapNotNull { child ->
                        val name = child.name ?: return@mapNotNull null
                        LocalFileItem(
                            id = child.uri.toString(),
                            name = name,
                            isDirectory = child.isDirectory,
                            sizeBytes = if (child.isDirectory) 0L else child.length().coerceAtLeast(0L),
                            lastModifiedMillis = child.lastModified(),
                            mimeType = child.type ?: guessMimeType(name, child.isDirectory),
                            pathDisplay = name,
                            rootType = LocalRootType.SAF_TREE,
                        )
                    }
                    .sortedWith(compareByDescending<LocalFileItem> { it.isDirectory }.thenBy { it.name.lowercase() })
            } else {
                val dir = File(itemOrRootId)
                if (!dir.exists() || !dir.isDirectory) return@withContext emptyList()
                val files = dir.listFiles() ?: return@withContext emptyList()
                files
                    .map { it.toLocalFileItem(rootType) }
                    .sortedWith(compareByDescending<LocalFileItem> { it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }

    @SuppressLint("Recycle")
    override suspend fun openInputStream(item: LocalFileItem): InputStream = withContext(Dispatchers.IO) {
        if (item.rootType == LocalRootType.SAF_TREE) {
            context.contentResolver.openInputStream(Uri.parse(item.id))
                ?: throw IOException("Unable to open local document stream for ${item.name}.")
        } else {
            FileInputStream(File(item.id))
        }
    }

    override suspend fun createFile(parent: LocalFileItem, name: String, mimeType: String): LocalFileItem =
        withContext(Dispatchers.IO) {
            val safeName = DriveQuerySanitizer.sanitizeFileName(name)
            val effectiveMime = mimeType.ifBlank { guessMimeType(safeName, false) }
            if (parent.rootType == LocalRootType.SAF_TREE) {
                val parentDoc = resolveDocumentFile(parent.id)
                    ?: throw IOException("Parent folder '${parent.name}' is no longer accessible.")
                parentDoc.findFile(safeName)?.delete()
                val created = parentDoc.createFile(effectiveMime, safeName)
                    ?: throw IOException("Failed to create '$safeName' inside '${parent.name}'.")
                LocalFileItem(
                    id = created.uri.toString(),
                    name = created.name ?: safeName,
                    isDirectory = false,
                    sizeBytes = 0L,
                    lastModifiedMillis = created.lastModified(),
                    mimeType = created.type ?: effectiveMime,
                    pathDisplay = "${parent.pathDisplay}/$safeName",
                    rootType = LocalRootType.SAF_TREE,
                )
            } else {
                val target = File(parent.id, safeName)
                target.parentFile?.mkdirs()
                if (!target.exists()) {
                    if (!target.createNewFile()) {
                        throw IOException("Failed to create local file '${target.name}'.")
                    }
                }
                target.toLocalFileItem(parent.rootType)
            }
        }

    @SuppressLint("Recycle")
    override suspend fun openOutputStream(item: LocalFileItem): OutputStream = withContext(Dispatchers.IO) {
        if (item.rootType == LocalRootType.SAF_TREE) {
            context.contentResolver.openOutputStream(Uri.parse(item.id), "w")
                ?: throw IOException("Unable to open output stream for ${item.name}.")
        } else {
            FileOutputStream(File(item.id))
        }
    }

    override suspend fun createDirectory(parent: LocalFileItem, name: String): LocalFileItem =
        withContext(Dispatchers.IO) {
            val safeName = DriveQuerySanitizer.sanitizeFileName(name)
            if (parent.rootType == LocalRootType.SAF_TREE) {
                val parentDoc = resolveDocumentFile(parent.id)
                    ?: throw IOException("Parent folder is not accessible.")
                val created = parentDoc.createDirectory(safeName)
                    ?: throw IOException("Failed to create folder '$safeName'.")
                LocalFileItem(
                    id = created.uri.toString(),
                    name = created.name ?: safeName,
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMillis = created.lastModified(),
                    mimeType = "vnd.android.document/directory",
                    pathDisplay = "${parent.pathDisplay}/$safeName",
                    rootType = LocalRootType.SAF_TREE,
                )
            } else {
                val dir = File(parent.id, safeName)
                if (!dir.exists() && !dir.mkdirs()) {
                    throw IOException("Failed to create directory '$safeName'.")
                }
                dir.toLocalFileItem(parent.rootType)
            }
        }

    override suspend fun rename(item: LocalFileItem, newName: String): LocalFileItem =
        withContext(Dispatchers.IO) {
            val safeName = DriveQuerySanitizer.sanitizeFileName(newName)
            if (item.rootType == LocalRootType.SAF_TREE) {
                val doc = resolveDocumentFile(item.id)
                    ?: throw IOException("Document '${item.name}' not found.")
                if (!doc.renameTo(safeName)) {
                    throw IOException("Unable to rename '${item.name}' to '$safeName'.")
                }
                item.copy(id = doc.uri.toString(), name = doc.name ?: safeName)
            } else {
                val src = File(item.id)
                val dest = File(src.parentFile, safeName)
                if (!src.renameTo(dest)) {
                    throw IOException("Unable to rename '${item.name}' to '$safeName'.")
                }
                dest.toLocalFileItem(item.rootType)
            }
        }

    override suspend fun delete(item: LocalFileItem): Boolean = withContext(Dispatchers.IO) {
        if (item.rootType == LocalRootType.SAF_TREE) {
            val doc = resolveDocumentFile(item.id) ?: return@withContext false
            doc.delete()
        } else {
            val file = File(item.id)
            if (!file.exists()) return@withContext false
            if (file.isDirectory) file.deleteRecursively() else file.delete()
        }
    }

    override suspend fun fileSize(item: LocalFileItem): Long = withContext(Dispatchers.IO) {
        if (item.rootType == LocalRootType.SAF_TREE) {
            resolveDocumentFile(item.id)?.length()?.coerceAtLeast(0L) ?: item.sizeBytes
        } else {
            File(item.id).length().coerceAtLeast(0L)
        }
    }

    private fun resolveDocumentFile(uriString: String): DocumentFile? {
        val uri = Uri.parse(uriString)
        val tree = DocumentFile.fromTreeUri(context, uri)
        if (tree != null && tree.exists()) return tree
        return DocumentFile.fromSingleUri(context, uri)
    }

    private fun File.toLocalFileItem(rootType: LocalRootType): LocalFileItem = LocalFileItem(
        id = absolutePath,
        name = name.ifBlank { absolutePath },
        isDirectory = isDirectory,
        sizeBytes = if (isDirectory) 0L else length().coerceAtLeast(0L),
        lastModifiedMillis = lastModified(),
        mimeType = guessMimeType(name, isDirectory),
        pathDisplay = absolutePath,
        rootType = rootType,
    )

    companion object {
        fun guessMimeType(fileName: String, isDirectory: Boolean): String {
            if (isDirectory) return "vnd.android.document/directory"
            val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
            if (ext.isEmpty()) return "application/octet-stream"
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }
}
