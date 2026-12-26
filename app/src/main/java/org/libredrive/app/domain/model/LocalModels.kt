package org.libredrive.app.domain.model

enum class LocalRootType(val label: String) {
    APP_WORKSPACE("App Workspace"),
    SAF_TREE("Linked Folder"),
    DEVICE_STORAGE("Device Storage"),
}

data class LocalRoot(
    val id: String,
    val displayName: String,
    val rootType: LocalRootType,
    val uriOrPath: String,
)

data class LocalFileItem(
    val id: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val mimeType: String,
    val pathDisplay: String,
    val rootType: LocalRootType,
)
