package org.libredrive.app.ui.files

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.libredrive.app.AppContainer
import org.libredrive.app.domain.model.BreadcrumbSegment
import org.libredrive.app.domain.model.DRIVE_ROOT_ID
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.LocalRoot
import org.libredrive.app.domain.model.LocalRootType
import org.libredrive.app.domain.model.SortDirection
import org.libredrive.app.domain.model.SortField
import org.libredrive.app.domain.model.TransferOperation

enum class FilePaneSource { LOCAL, DRIVE }

data class FilesUiState(
    val activeSource: FilePaneSource = FilePaneSource.LOCAL,
    val searchQuery: String = "",
    val sortField: SortField = SortField.NAME,
    val sortDirection: SortDirection = SortDirection.ASCENDING,

    // Local state
    val localRoots: List<LocalRoot> = emptyList(),
    val localRootSelected: LocalRoot? = null,
    val localCurrentDir: LocalFileItem? = null,
    val localBreadcrumbs: List<BreadcrumbSegment> = emptyList(),
    val localItems: List<LocalFileItem> = emptyList(),
    val isLoadingLocal: Boolean = false,
    val selectedLocalIds: Set<String> = emptySet(),
    val isAllFilesAccessGranted: Boolean = false,

    // Drive state
    val driveTrashView: Boolean = false,
    val driveBreadcrumbs: List<BreadcrumbSegment> = listOf(BreadcrumbSegment(DRIVE_ROOT_ID, "My Drive")),
    val driveItems: List<DriveFile> = emptyList(),
    val driveNextPageToken: String? = null,
    val isLoadingDrive: Boolean = false,
    val selectedDriveIds: Set<String> = emptySet(),

    // Folder picker state (for Move in Drive or choosing Upload destination)
    val pickerFolders: List<DriveFile> = emptyList(),
    val pickerBreadcrumbs: List<BreadcrumbSegment> = listOf(BreadcrumbSegment(DRIVE_ROOT_ID, "My Drive")),
    val isLoadingPicker: Boolean = false,

    val errorMessage: String? = null,
    val infoMessage: String? = null,
) {
    val currentDriveFolderId: String
        get() = driveBreadcrumbs.lastOrNull()?.id ?: DRIVE_ROOT_ID
    val currentDriveFolderLabel: String
        get() = driveBreadcrumbs.lastOrNull()?.label ?: "My Drive"
    val pickerCurrentFolderId: String
        get() = pickerBreadcrumbs.lastOrNull()?.id ?: DRIVE_ROOT_ID
    val currentLocalTargetLabel: String
        get() = localCurrentDir?.name ?: localRootSelected?.displayName ?: "App Workspace"
}

class FilesViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FilesUiState())
    val uiState: StateFlow<FilesUiState> = _uiState.asStateFlow()

    val authState = container.authRepository.state
    val pgpState = container.pgpKeyRepository.state
    val transferTasks = container.transferManager.tasks

    init {
        viewModelScope.launch {
            container.settingsRepository.settings.collectLatest { settings ->
                reloadLocalRoots(settings.safTreeUris)
            }
        }
        viewModelScope.launch {
            container.authRepository.state.collectLatest { auth ->
                if (auth.isSignedIn && _uiState.value.driveItems.isEmpty() && !_uiState.value.isLoadingDrive) {
                    refreshDrive(resetPage = true)
                }
            }
        }
    }

    fun switchSource(source: FilePaneSource) {
        _uiState.update {
            it.copy(
                activeSource = source,
                selectedLocalIds = emptySet(),
                selectedDriveIds = emptySet(),
                errorMessage = null,
            )
        }
        if (source == FilePaneSource.DRIVE && container.authRepository.state.value.isSignedIn) {
            refreshDrive(resetPage = true)
        } else if (source == FilePaneSource.LOCAL) {
            refreshLocal()
        }
    }

    fun updateSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        if (_uiState.value.activeSource == FilePaneSource.DRIVE) {
            refreshDrive(resetPage = true)
        } else {
            refreshLocal()
        }
    }

    fun setSort(field: SortField, direction: SortDirection) {
        _uiState.update { it.copy(sortField = field, sortDirection = direction) }
        if (_uiState.value.activeSource == FilePaneSource.DRIVE) {
            refreshDrive(resetPage = true)
        } else {
            refreshLocal()
        }
    }

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, infoMessage = null) }
    }

    // --- Local storage actions ---

    private suspend fun reloadLocalRoots(safUris: Set<String>) {
        val granted = container.localFileRepository.isAllFilesAccessGranted()
        val roots = container.localFileRepository.getRoots(safUris)
        val currentRoot = _uiState.value.localRootSelected
        val matchedRoot = roots.firstOrNull { it.id == currentRoot?.id } ?: roots.firstOrNull()
        _uiState.update {
            it.copy(
                localRoots = roots,
                localRootSelected = matchedRoot,
                isAllFilesAccessGranted = granted,
            )
        }
        if (matchedRoot != null && _uiState.value.localCurrentDir == null) {
            selectLocalRoot(matchedRoot)
        } else {
            refreshLocal()
        }
    }

    fun refreshLocalPermissionState() {
        viewModelScope.launch {
            val currentSaf = _uiState.value.localRoots
                .filter { it.rootType == LocalRootType.SAF_TREE }
                .map { it.uriOrPath }
                .toSet()
            reloadLocalRoots(currentSaf)
        }
    }

    fun addSafTreeUri(uri: Uri) {
        container.localFileRepository.persistSafPermission(uri)
        viewModelScope.launch {
            container.settingsRepository.addSafTreeUri(uri.toString())
            _uiState.update { it.copy(infoMessage = "Linked local folder.") }
        }
    }

    fun selectLocalRoot(root: LocalRoot) {
        val rootDir = LocalFileItem(
            id = root.id,
            name = root.displayName,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMillis = 0L,
            mimeType = "vnd.android.document/directory",
            pathDisplay = root.displayName,
            rootType = root.rootType,
        )
        _uiState.update {
            it.copy(
                localRootSelected = root,
                localCurrentDir = rootDir,
                localBreadcrumbs = listOf(BreadcrumbSegment(root.id, root.displayName)),
                selectedLocalIds = emptySet(),
            )
        }
        refreshLocal()
    }

    fun openLocalDirectory(item: LocalFileItem) {
        if (!item.isDirectory) return
        _uiState.update { state ->
            state.copy(
                localCurrentDir = item,
                localBreadcrumbs = state.localBreadcrumbs + BreadcrumbSegment(item.id, item.name),
                selectedLocalIds = emptySet(),
            )
        }
        refreshLocal()
    }

    fun navigateLocalBreadcrumb(index: Int) {
        val state = _uiState.value
        if (index !in state.localBreadcrumbs.indices) return
        val target = state.localBreadcrumbs[index]
        val rootType = state.localRootSelected?.rootType ?: LocalRootType.APP_WORKSPACE
        val targetDir = LocalFileItem(
            id = target.id,
            name = target.label,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMillis = 0L,
            mimeType = "vnd.android.document/directory",
            pathDisplay = target.label,
            rootType = rootType,
        )
        _uiState.update {
            it.copy(
                localCurrentDir = targetDir,
                localBreadcrumbs = it.localBreadcrumbs.take(index + 1),
                selectedLocalIds = emptySet(),
            )
        }
        refreshLocal()
    }

    fun refreshLocal() {
        val state = _uiState.value
        val dir = state.localCurrentDir ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingLocal = true, errorMessage = null) }
            try {
                val raw = container.localFileRepository.listChildren(dir.id, dir.rootType)
                val q = _uiState.value.searchQuery.trim().lowercase()
                val filtered = if (q.isEmpty()) raw else raw.filter { it.name.lowercase().contains(q) }
                val sorted = sortLocalItems(filtered, _uiState.value.sortField, _uiState.value.sortDirection)
                _uiState.update { it.copy(localItems = sorted, isLoadingLocal = false) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingLocal = false,
                        errorMessage = e.message ?: "Unable to read local folder.",
                    )
                }
            }
        }
    }

    fun toggleLocalSelection(id: String) {
        _uiState.update { state ->
            val updated = if (id in state.selectedLocalIds) state.selectedLocalIds - id else state.selectedLocalIds + id
            state.copy(selectedLocalIds = updated)
        }
    }

    fun clearLocalSelection() {
        _uiState.update { it.copy(selectedLocalIds = emptySet()) }
    }

    fun createLocalFolder(name: String) {
        val dir = _uiState.value.localCurrentDir ?: return
        viewModelScope.launch {
            try {
                container.localFileRepository.createDirectory(dir, name)
                _uiState.update { it.copy(infoMessage = "Created local folder '$name'.") }
                refreshLocal()
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not create local folder.") }
            }
        }
    }

    fun renameLocalItem(item: LocalFileItem, newName: String) {
        val actualNewName = org.libredrive.app.security.pgp.PgpFileNaming.preserveSuffixOnRename(item.name, newName)
        viewModelScope.launch {
            try {
                container.localFileRepository.rename(item, actualNewName)
                _uiState.update { it.copy(infoMessage = "Renamed to '${newName.trim()}'.") }
                refreshLocal()
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not rename item.") }
            }
        }
    }

    fun encryptLocalFile(item: LocalFileItem, deletePlaintextAfterVerify: Boolean = true) {
        val parentDir = _uiState.value.localCurrentDir ?: return
        viewModelScope.launch {
            container.transferManager.encryptLocalFileInPlace(parentDir, item, deletePlaintextAfterVerify)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            infoMessage = "Encrypted '${item.name}' on disk with OpenPGP.",
                            selectedLocalIds = it.selectedLocalIds - item.id,
                        )
                    }
                    refreshLocal()
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Local PGP encryption failed.") }
                }
        }
    }

    fun decryptLocalFile(item: LocalFileItem) {
        val parentDir = _uiState.value.localCurrentDir ?: return
        viewModelScope.launch {
            container.transferManager.decryptLocalFileCopy(parentDir, item)
                .onSuccess { decrypted ->
                    _uiState.update { it.copy(infoMessage = "Decrypted copy saved as '${decrypted.name}'.") }
                    refreshLocal()
                }
                .onFailure { err ->
                    _uiState.update { it.copy(errorMessage = err.message ?: "Local PGP decryption failed.") }
                }
        }
    }

    fun deleteLocalItem(item: LocalFileItem) {
        viewModelScope.launch {
            try {
                val ok = container.localFileRepository.delete(item)
                if (ok) {
                    _uiState.update { it.copy(infoMessage = "Deleted '${item.name}'.", selectedLocalIds = it.selectedLocalIds - item.id) }
                    refreshLocal()
                } else {
                    _uiState.update { it.copy(errorMessage = "Could not delete '${item.name}'.") }
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Delete failed.") }
            }
        }
    }

    fun transferLocalToDrive(items: List<LocalFileItem>, operation: TransferOperation, targetDriveFolderId: String? = null) {
        if (!container.authRepository.state.value.isSignedIn) {
            _uiState.update { it.copy(errorMessage = "Connect Google Drive in Setup before transferring files.") }
            return
        }
        val destId = targetDriveFolderId ?: _uiState.value.currentDriveFolderId
        items.forEach { item ->
            container.transferManager.enqueueLocalToDrive(
                item = item,
                targetDriveParentId = destId,
                operation = operation,
                onComplete = {
                    if (operation == TransferOperation.MOVE) refreshLocal()
                    if (_uiState.value.activeSource == FilePaneSource.DRIVE) refreshDrive(resetPage = true)
                },
            )
        }
        val verb = if (operation == TransferOperation.MOVE) "Moving" else "Copying"
        _uiState.update {
            it.copy(
                selectedLocalIds = emptySet(),
                infoMessage = "$verb ${items.size} item(s) to Google Drive (${_uiState.value.currentDriveFolderLabel}). Track live speed in Status.",
            )
        }
    }

    // --- Google Drive actions ---

    fun toggleTrashView(showTrash: Boolean) {
        _uiState.update {
            it.copy(
                driveTrashView = showTrash,
                driveBreadcrumbs = if (showTrash) {
                    listOf(BreadcrumbSegment("trash", "Trash"))
                } else {
                    listOf(BreadcrumbSegment(DRIVE_ROOT_ID, "My Drive"))
                },
                selectedDriveIds = emptySet(),
            )
        }
        refreshDrive(resetPage = true)
    }

    fun openDriveFolder(folder: DriveFile) {
        if (!folder.isFolder) return
        _uiState.update { state ->
            state.copy(
                driveTrashView = false,
                driveBreadcrumbs = state.driveBreadcrumbs + BreadcrumbSegment(folder.id, folder.name),
                selectedDriveIds = emptySet(),
                searchQuery = "",
            )
        }
        refreshDrive(resetPage = true)
    }

    fun navigateDriveBreadcrumb(index: Int) {
        val state = _uiState.value
        if (index !in state.driveBreadcrumbs.indices) return
        _uiState.update {
            it.copy(
                driveBreadcrumbs = it.driveBreadcrumbs.take(index + 1),
                selectedDriveIds = emptySet(),
            )
        }
        refreshDrive(resetPage = true)
    }

    fun refreshDrive(resetPage: Boolean = true) {
        if (!container.authRepository.state.value.isSignedIn) return
        val state = _uiState.value
        val pageToken = if (resetPage) null else state.driveNextPageToken
        if (!resetPage && pageToken == null) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDrive = true, errorMessage = null) }
            try {
                val query = state.searchQuery.trim().takeIf { it.isNotEmpty() }
                val parentId = if (state.driveTrashView || query != null) null else state.currentDriveFolderId
                val page = container.driveClient.listFiles(
                    parentId = parentId,
                    searchQuery = query,
                    pageToken = pageToken,
                    trashed = state.driveTrashView,
                    sortField = state.sortField,
                    sortDirection = state.sortDirection,
                )
                _uiState.update { current ->
                    current.copy(
                        driveItems = if (resetPage) page.files else current.driveItems + page.files,
                        driveNextPageToken = page.nextPageToken,
                        isLoadingDrive = false,
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingDrive = false,
                        errorMessage = e.message ?: "Failed to load Google Drive files.",
                    )
                }
            }
        }
    }

    fun toggleDriveSelection(id: String) {
        _uiState.update { state ->
            val updated = if (id in state.selectedDriveIds) state.selectedDriveIds - id else state.selectedDriveIds + id
            state.copy(selectedDriveIds = updated)
        }
    }

    fun clearDriveSelection() {
        _uiState.update { it.copy(selectedDriveIds = emptySet()) }
    }

    fun createDriveFolder(name: String) {
        val parentId = _uiState.value.currentDriveFolderId
        viewModelScope.launch {
            try {
                container.driveClient.createFolder(name, parentId)
                _uiState.update { it.copy(infoMessage = "Created Drive folder '$name'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to create folder on Drive.") }
            }
        }
    }

    fun renameDriveItem(file: DriveFile, newName: String) {
        val actualNewName = org.libredrive.app.security.pgp.PgpFileNaming.preserveSuffixOnRename(file.name, newName)
        viewModelScope.launch {
            try {
                container.driveClient.renameFile(file.id, actualNewName)
                _uiState.update { it.copy(infoMessage = "Renamed to '${newName.trim()}'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to rename on Drive.") }
            }
        }
    }

    fun trashDriveItem(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.trashFile(file.id)
                _uiState.update { it.copy(infoMessage = "Moved '${file.name}' to Trash.", selectedDriveIds = it.selectedDriveIds - file.id) }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not move to Trash.") }
            }
        }
    }

    fun restoreDriveItem(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.restoreFile(file.id)
                _uiState.update { it.copy(infoMessage = "Restored '${file.name}'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not restore file.") }
            }
        }
    }

    fun deleteDriveItemPermanently(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.deleteFilePermanently(file.id)
                _uiState.update { it.copy(infoMessage = "Permanently deleted '${file.name}'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Permanent delete failed.") }
            }
        }
    }

    fun toggleStar(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.toggleStar(file.id, !file.starred)
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to update star status.") }
            }
        }
    }

    fun copyDriveFileInPlace(file: DriveFile) {
        viewModelScope.launch {
            try {
                container.driveClient.copyFile(file.id, "Copy of ${file.name}", _uiState.value.currentDriveFolderId)
                _uiState.update { it.copy(infoMessage = "Created copy of '${file.name}'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to duplicate file.") }
            }
        }
    }

    fun moveDriveFile(file: DriveFile, newParentId: String) {
        viewModelScope.launch {
            try {
                container.driveClient.moveFile(file.id, file.parents, newParentId)
                _uiState.update { it.copy(infoMessage = "Moved '${file.name}'.") }
                refreshDrive(resetPage = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Failed to move file.") }
            }
        }
    }

    fun transferDriveToLocal(files: List<DriveFile>, operation: TransferOperation) {
        val targetDir = _uiState.value.localCurrentDir ?: container.localFileRepository.getAppWorkspaceRoot()
        files.forEach { file ->
            container.transferManager.enqueueDriveToLocal(
                driveFile = file,
                targetLocalDir = targetDir,
                operation = operation,
                onComplete = {
                    refreshLocal()
                    if (operation == TransferOperation.MOVE) refreshDrive(resetPage = true)
                },
            )
        }
        val verb = if (operation == TransferOperation.MOVE) "Moving" else "Copying"
        _uiState.update {
            it.copy(
                selectedDriveIds = emptySet(),
                infoMessage = "$verb ${files.size} item(s) to '${targetDir.name}'. Track progress in Status.",
            )
        }
    }

    // --- Drive Folder Picker ---

    fun openDriveFolderPicker() {
        _uiState.update { it.copy(pickerBreadcrumbs = listOf(BreadcrumbSegment(DRIVE_ROOT_ID, "My Drive"))) }
        loadPickerFolders(DRIVE_ROOT_ID)
    }

    fun enterPickerFolder(folder: DriveFile) {
        _uiState.update { it.copy(pickerBreadcrumbs = it.pickerBreadcrumbs + BreadcrumbSegment(folder.id, folder.name)) }
        loadPickerFolders(folder.id)
    }

    fun navigatePickerBreadcrumb(index: Int) {
        val crumbs = _uiState.value.pickerBreadcrumbs
        if (index !in crumbs.indices) return
        val next = crumbs.take(index + 1)
        _uiState.update { it.copy(pickerBreadcrumbs = next) }
        loadPickerFolders(next.last().id)
    }

    fun applyPickerAsDriveDestination() {
        val chosen = _uiState.value.pickerBreadcrumbs
        if (chosen.isNotEmpty()) {
            _uiState.update {
                it.copy(
                    driveTrashView = false,
                    driveBreadcrumbs = chosen,
                    infoMessage = "Drive destination set to '${chosen.last().label}'.",
                )
            }
        }
    }

    private fun loadPickerFolders(parentId: String) {
        if (!container.authRepository.state.value.isSignedIn) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingPicker = true) }
            try {
                val page = container.driveClient.listFiles(
                    customQuery = "'$parentId' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false",
                    pageSize = 100,
                    trashed = null,
                )
                _uiState.update { it.copy(pickerFolders = page.files, isLoadingPicker = false) }
            } catch (_: Exception) {
                _uiState.update { it.copy(pickerFolders = emptyList(), isLoadingPicker = false) }
            }
        }
    }

    fun cancelTransfer(taskId: String) = container.transferManager.cancelTask(taskId)

    private fun sortLocalItems(
        items: List<LocalFileItem>,
        field: SortField,
        direction: SortDirection,
    ): List<LocalFileItem> {
        val comparator = when (field) {
            SortField.NAME -> compareBy<LocalFileItem> { it.name.lowercase() }
            SortField.MODIFIED_TIME -> compareBy<LocalFileItem> { it.lastModifiedMillis }
            SortField.SIZE -> compareBy<LocalFileItem> { it.sizeBytes }
        }
        val directed = if (direction == SortDirection.ASCENDING) comparator else comparator.reversed()
        return items.sortedWith(compareByDescending<LocalFileItem> { it.isDirectory }.then(directed))
    }
}
