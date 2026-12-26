package org.libredrive.app.ui.files

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestoreFromTrash
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.libredrive.app.domain.model.DriveFile
import org.libredrive.app.domain.model.LocalFileItem
import org.libredrive.app.domain.model.SortDirection
import org.libredrive.app.domain.model.SortField
import org.libredrive.app.domain.model.TransferOperation
import org.libredrive.app.domain.util.Formatters
import org.libredrive.app.ui.components.ActiveTransferMiniBar
import org.libredrive.app.ui.components.BreadcrumbBar
import org.libredrive.app.ui.components.ConfirmActionDialog
import org.libredrive.app.ui.components.NotConnectedCallout
import org.libredrive.app.ui.components.TextInputDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import org.libredrive.app.security.pgp.PgpFileNaming
import org.libredrive.app.ui.components.fileIconForMime

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(
    viewModel: FilesViewModel,
    onOpenSetup: () -> Unit,
    onOpenStatus: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val auth by viewModel.authState.collectAsState()
    val pgp by viewModel.pgpState.collectAsState()
    val transfers by viewModel.transferTasks.collectAsState()
    val context = LocalContext.current

    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var renameLocalTarget by remember { mutableStateOf<LocalFileItem?>(null) }
    var renameDriveTarget by remember { mutableStateOf<DriveFile?>(null) }
    var deleteLocalTarget by remember { mutableStateOf<LocalFileItem?>(null) }
    var deleteDriveTarget by remember { mutableStateOf<DriveFile?>(null) }
    var detailsDriveTarget by remember { mutableStateOf<DriveFile?>(null) }
    var detailsLocalTarget by remember { mutableStateOf<LocalFileItem?>(null) }
    var folderPickerAction by remember { mutableStateOf<FolderPickerMode?>(null) }

    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            viewModel.addSafTreeUri(uri)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshLocalPermissionState()
    }

    LaunchedEffect(state.infoMessage, state.errorMessage) {
        state.infoMessage?.let {
            onShowMessage(it)
            viewModel.clearMessages()
        }
        state.errorMessage?.let {
            onShowMessage(it)
            viewModel.clearMessages()
        }
    }

    val activeTransfer = transfers.firstOrNull { it.status.isActive }
    val hasLocalSelection = state.selectedLocalIds.isNotEmpty()
    val hasDriveSelection = state.selectedDriveIds.isNotEmpty()

    Scaffold(
        floatingActionButton = {
            val canCreate = state.activeSource == FilePaneSource.LOCAL ||
                (auth.isSignedIn && !state.driveTrashView)
            if (canCreate && !hasLocalSelection && !hasDriveSelection) {
                FloatingActionButton(
                    onClick = { showCreateFolderDialog = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = "Create folder")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "LibreDrive PGP",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (pgp.isEnabled && pgp.isReadyToEncrypt) {
                        Spacer(modifier = Modifier.width(8.dp))
                        PgpBadgePill()
                    }
                }
                Row {
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort files")
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false },
                        ) {
                            SortField.entries.forEach { field ->
                                DropdownMenuItem(
                                    text = { Text("Sort by ${field.displayName}") },
                                    onClick = {
                                        val nextDir = if (state.sortField == field && state.sortDirection == SortDirection.ASCENDING) {
                                            SortDirection.DESCENDING
                                        } else {
                                            SortDirection.ASCENDING
                                        }
                                        viewModel.setSort(field, nextDir)
                                        showSortMenu = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            if (state.activeSource == FilePaneSource.LOCAL) {
                                viewModel.refreshLocal()
                            } else {
                                viewModel.refreshDrive(resetPage = true)
                            }
                        },
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh")
                    }
                }
            }

            // Segmented source switch
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                SegmentedButton(
                    selected = state.activeSource == FilePaneSource.LOCAL,
                    onClick = { viewModel.switchSource(FilePaneSource.LOCAL) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = { Icon(Icons.Filled.PhoneAndroid, contentDescription = null, modifier = Modifier.size(18.dp)) },
                ) {
                    Text("Local Storage")
                }
                SegmentedButton(
                    selected = state.activeSource == FilePaneSource.DRIVE,
                    onClick = { viewModel.switchSource(FilePaneSource.DRIVE) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = { Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(18.dp)) },
                ) {
                    Text("Google Drive")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Search bar
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = { viewModel.updateSearchQuery(it) },
                placeholder = {
                    Text(
                        if (state.activeSource == FilePaneSource.LOCAL) "Filter local folder..." else "Search Google Drive...",
                    )
                },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.updateSearchQuery("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )

            // Active transfer mini banner
            if (activeTransfer != null) {
                Spacer(modifier = Modifier.height(6.dp))
                ActiveTransferMiniBar(
                    task = activeTransfer,
                    onCancel = { viewModel.cancelTransfer(activeTransfer.id) },
                    onOpenStatus = onOpenStatus,
                )
            }

            // Contextual multi-select action bar
            if (state.activeSource == FilePaneSource.LOCAL && hasLocalSelection) {
                val selectedItems = state.localItems.filter { it.id in state.selectedLocalIds }
                SelectionActionBar(
                    count = selectedItems.size,
                    primaryLabel = "Copy → Drive",
                    secondaryLabel = "Move → Drive",
                    onPrimary = { viewModel.transferLocalToDrive(selectedItems, TransferOperation.COPY) },
                    onSecondary = { viewModel.transferLocalToDrive(selectedItems, TransferOperation.MOVE) },
                    onClear = { viewModel.clearLocalSelection() },
                )
            } else if (state.activeSource == FilePaneSource.DRIVE && hasDriveSelection) {
                val selectedFiles = state.driveItems.filter { it.id in state.selectedDriveIds }
                SelectionActionBar(
                    count = selectedFiles.size,
                    primaryLabel = "Copy → Local",
                    secondaryLabel = "Move → Local",
                    onPrimary = { viewModel.transferDriveToLocal(selectedFiles, TransferOperation.COPY) },
                    onSecondary = { viewModel.transferDriveToLocal(selectedFiles, TransferOperation.MOVE) },
                    onClear = { viewModel.clearDriveSelection() },
                )
            }

            if (state.activeSource == FilePaneSource.LOCAL) {
                // Local roots bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    state.localRoots.forEach { root ->
                        FilterChip(
                            selected = state.localRootSelected?.id == root.id,
                            onClick = { viewModel.selectLocalRoot(root) },
                            label = { Text(root.displayName) },
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = { safTreeLauncher.launch(null) },
                        label = { Text("Link Folder") },
                        leadingIcon = {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                    )
                }

                // Target Drive folder summary pill
                if (auth.isSignedIn) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clickable {
                                viewModel.openDriveFolderPicker()
                                folderPickerAction = FolderPickerMode.SelectUploadDestination
                            },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CloudUpload,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Drive destination: ${state.currentDriveFolderLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Change",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                // Optional All Files Access helper on Android 11+
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !state.isAllFilesAccessGranted) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Use 'Link Folder' above (privacy-first SAF) or optionally enable full device storage.",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    try {
                                        context.startActivity(intent)
                                    } catch (_: Exception) {
                                        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    }
                                },
                            ) {
                                Text("Enable")
                            }
                        }
                    }
                }

                BreadcrumbBar(
                    segments = state.localBreadcrumbs,
                    onSegmentClick = { viewModel.navigateLocalBreadcrumb(it) },
                )
                HorizontalDivider()

                if (state.isLoadingLocal) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else if (state.localItems.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Filled.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(48.dp),
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("This local folder is empty", style = MaterialTheme.typography.titleSmall)
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Tap 'Link Folder' to browse Downloads, DCIM, or SD cards, or create a folder with +.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 96.dp),
                    ) {
                        items(state.localItems, key = { it.id }) { item ->
                            val isSelected = item.id in state.selectedLocalIds
                            LocalFileRow(
                                item = item,
                                isSelected = isSelected,
                                pgpEnabled = pgp.isEnabled,
                                canEncrypt = pgp.isReadyToEncrypt,
                                canDecrypt = pgp.isReadyToDecrypt,
                                onClick = {
                                    if (hasLocalSelection) {
                                        viewModel.toggleLocalSelection(item.id)
                                    } else if (item.isDirectory) {
                                        viewModel.openLocalDirectory(item)
                                    } else {
                                        detailsLocalTarget = item
                                    }
                                },
                                onLongClick = { viewModel.toggleLocalSelection(item.id) },
                                onCopyToDrive = { viewModel.transferLocalToDrive(listOf(item), TransferOperation.COPY) },
                                onMoveToDrive = { viewModel.transferLocalToDrive(listOf(item), TransferOperation.MOVE) },
                                onCopyToSpecificFolder = {
                                    viewModel.openDriveFolderPicker()
                                    folderPickerAction = FolderPickerMode.UploadToChosenFolder(item, TransferOperation.COPY)
                                },
                                onEncryptOnDisk = { viewModel.encryptLocalFile(item) },
                                onDecryptCopy = { viewModel.decryptLocalFile(item) },
                                onRename = { renameLocalTarget = item },
                                onDelete = { deleteLocalTarget = item },
                                onDetails = { detailsLocalTarget = item },
                            )
                        }
                    }
                }
            } else {
                // Google Drive pane
                if (!auth.isSignedIn) {
                    Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        NotConnectedCallout(onOpenSetup = onOpenSetup)
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !state.driveTrashView,
                            onClick = { viewModel.toggleTrashView(false) },
                            label = { Text("My Drive") },
                        )
                        FilterChip(
                            selected = state.driveTrashView,
                            onClick = { viewModel.toggleTrashView(true) },
                            label = { Text("Trash") },
                        )
                    }

                    BreadcrumbBar(
                        segments = state.driveBreadcrumbs,
                        onSegmentClick = { viewModel.navigateDriveBreadcrumb(it) },
                    )
                    HorizontalDivider()

                    if (state.isLoadingDrive && state.driveItems.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (state.driveItems.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Filled.Cloud,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(48.dp),
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    if (state.driveTrashView) "Trash is empty" else "No files found here",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 96.dp),
                        ) {
                            items(state.driveItems, key = { it.id }) { file ->
                                val isSelected = file.id in state.selectedDriveIds
                                DriveFileRow(
                                    file = file,
                                    isSelected = isSelected,
                                    inTrash = state.driveTrashView,
                                    pgpEnabled = pgp.isEnabled,
                                    onClick = {
                                        if (hasDriveSelection) {
                                            viewModel.toggleDriveSelection(file.id)
                                        } else if (file.isFolder && !state.driveTrashView) {
                                            viewModel.openDriveFolder(file)
                                        } else {
                                            detailsDriveTarget = file
                                        }
                                    },
                                    onLongClick = { viewModel.toggleDriveSelection(file.id) },
                                    onDownloadCopy = { viewModel.transferDriveToLocal(listOf(file), TransferOperation.COPY) },
                                    onDownloadMove = { viewModel.transferDriveToLocal(listOf(file), TransferOperation.MOVE) },
                                    onRename = { renameDriveTarget = file },
                                    onMoveFolder = {
                                        viewModel.openDriveFolderPicker()
                                        folderPickerAction = FolderPickerMode.MoveDriveItem(file)
                                    },
                                    onToggleStar = { viewModel.toggleStar(file) },
                                    onCopyInPlace = { viewModel.copyDriveFileInPlace(file) },
                                    onTrashOrDelete = { deleteDriveTarget = file },
                                    onRestore = { viewModel.restoreDriveItem(file) },
                                    onDetails = { detailsDriveTarget = file },
                                )
                            }
                            if (state.driveNextPageToken != null) {
                                item {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        OutlinedButton(
                                            onClick = { viewModel.refreshDrive(resetPage = false) },
                                            enabled = !state.isLoadingDrive,
                                        ) {
                                            if (state.isLoadingDrive) {
                                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            } else {
                                                Text("Load more")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialogs
    if (showCreateFolderDialog) {
        TextInputDialog(
            title = if (state.activeSource == FilePaneSource.LOCAL) "New Local Folder" else "New Drive Folder",
            initialValue = "",
            label = "Folder name",
            confirmLabel = "Create",
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { name ->
                if (state.activeSource == FilePaneSource.LOCAL) {
                    viewModel.createLocalFolder(name)
                } else {
                    viewModel.createDriveFolder(name)
                }
                showCreateFolderDialog = false
            },
        )
    }

    renameLocalTarget?.let { target ->
        TextInputDialog(
            title = "Rename Local Item",
            initialValue = PgpFileNaming.displayName(target.name, pgp.isEnabled),
            label = "New name",
            confirmLabel = "Rename",
            onDismiss = { renameLocalTarget = null },
            onConfirm = { name ->
                viewModel.renameLocalItem(target, name)
                renameLocalTarget = null
            },
        )
    }

    renameDriveTarget?.let { target ->
        TextInputDialog(
            title = "Rename Drive Item",
            initialValue = PgpFileNaming.displayName(target.name, pgp.isEnabled),
            label = "New name",
            confirmLabel = "Rename",
            onDismiss = { renameDriveTarget = null },
            onConfirm = { name ->
                viewModel.renameDriveItem(target, name)
                renameDriveTarget = null
            },
        )
    }

    deleteLocalTarget?.let { target ->
        val displayTitle = PgpFileNaming.displayName(target.name, pgp.isEnabled)
        ConfirmActionDialog(
            title = "Delete local item?",
            message = "This will permanently delete '$displayTitle' from local storage.",
            confirmLabel = "Delete",
            isDestructive = true,
            onDismiss = { deleteLocalTarget = null },
            onConfirm = {
                viewModel.deleteLocalItem(target)
                deleteLocalTarget = null
            },
        )
    }

    deleteDriveTarget?.let { target ->
        val permanent = state.driveTrashView
        val displayTitle = PgpFileNaming.displayName(target.name, pgp.isEnabled)
        ConfirmActionDialog(
            title = if (permanent) "Permanently delete?" else "Move to Trash?",
            message = if (permanent) {
                "'$displayTitle' will be permanently removed from Google Drive. This cannot be undone."
            } else {
                "'$displayTitle' will be moved to Google Drive Trash."
            },
            confirmLabel = if (permanent) "Delete Forever" else "Move to Trash",
            isDestructive = permanent,
            onDismiss = { deleteDriveTarget = null },
            onConfirm = {
                if (permanent) {
                    viewModel.deleteDriveItemPermanently(target)
                } else {
                    viewModel.trashDriveItem(target)
                }
                deleteDriveTarget = null
            },
        )
    }

    detailsDriveTarget?.let { file ->
        val displayTitle = PgpFileNaming.displayName(file.name, pgp.isEnabled)
        val isPgp = !file.isFolder && PgpFileNaming.isPgpFile(file.name, file.mimeType)
        AlertDialog(
            onDismissRequest = { detailsDriveTarget = null },
            title = { Text(displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailRow("Type", file.mimeType)
                    DetailRow("Size", if (file.isFolder) "Folder" else Formatters.formatBytes(file.effectiveQuotaBytes))
                    if (isPgp) {
                        DetailRow("Encryption", "OpenPGP (AES-256 + MDC)")
                        if (file.name != displayTitle) {
                            DetailRow("Stored As", file.name)
                        }
                    }
                    if (!file.md5Checksum.isNullOrBlank()) {
                        DetailRow("MD5", file.md5Checksum)
                    }
                    DetailRow("Starred", if (file.starred) "Yes" else "No")
                    DetailRow("Shared", if (file.isShared) "Yes" else "No")
                }
            },
            confirmButton = {
                TextButton(onClick = { detailsDriveTarget = null }) { Text("Close") }
            },
        )
    }

    detailsLocalTarget?.let { item ->
        val displayTitle = PgpFileNaming.displayName(item.name, pgp.isEnabled)
        val isPgp = !item.isDirectory && PgpFileNaming.isPgpFile(item.name, item.mimeType)
        AlertDialog(
            onDismissRequest = { detailsLocalTarget = null },
            title = { Text(displayTitle, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailRow("Location", item.rootType.label)
                    DetailRow("Type", item.mimeType)
                    DetailRow("Size", if (item.isDirectory) "Folder" else Formatters.formatBytes(item.sizeBytes))
                    if (isPgp) {
                        DetailRow("Encryption", "OpenPGP (AES-256 + MDC)")
                        if (item.name != displayTitle) {
                            DetailRow("Stored As", item.name)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.transferLocalToDrive(listOf(item), TransferOperation.COPY)
                        detailsLocalTarget = null
                    },
                ) {
                    Text("Copy to Drive")
                }
            },
            dismissButton = {
                TextButton(onClick = { detailsLocalTarget = null }) { Text("Close") }
            },
        )
    }

    folderPickerAction?.let { mode ->
        AlertDialog(
            onDismissRequest = { folderPickerAction = null },
            title = {
                Text(
                    when (mode) {
                        is FolderPickerMode.MoveDriveItem -> "Move '${PgpFileNaming.displayName(mode.file.name, pgp.isEnabled)}' to..."
                        is FolderPickerMode.UploadToChosenFolder -> "Choose Drive Destination"
                        FolderPickerMode.SelectUploadDestination -> "Select Default Drive Folder"
                    },
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    BreadcrumbBar(
                        segments = state.pickerBreadcrumbs,
                        onSegmentClick = { viewModel.navigatePickerBreadcrumb(it) },
                    )
                    HorizontalDivider()
                    if (state.isLoadingPicker) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    } else if (state.pickerFolders.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(120.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("No subfolders here.", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxWidth().height(200.dp)) {
                            items(state.pickerFolders, key = { it.id }) { folder ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { viewModel.enterPickerFolder(folder) }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val (icon, tint) = fileIconForMime(folder.mimeType, folder.name, true)
                                    Icon(icon, contentDescription = null, tint = tint)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val destId = state.pickerCurrentFolderId
                        when (mode) {
                            is FolderPickerMode.MoveDriveItem -> viewModel.moveDriveFile(mode.file, destId)
                            is FolderPickerMode.UploadToChosenFolder -> {
                                viewModel.transferLocalToDrive(listOf(mode.localItem), mode.operation, destId)
                            }
                            FolderPickerMode.SelectUploadDestination -> {
                                viewModel.applyPickerAsDriveDestination()
                            }
                        }
                        folderPickerAction = null
                    },
                ) {
                    Text("Use This Folder")
                }
            },
            dismissButton = {
                TextButton(onClick = { folderPickerAction = null }) { Text("Cancel") }
            },
        )
    }
}

private sealed interface FolderPickerMode {
    data class MoveDriveItem(val file: DriveFile) : FolderPickerMode
    data class UploadToChosenFolder(val localItem: LocalFileItem, val operation: TransferOperation) : FolderPickerMode
    data object SelectUploadDestination : FolderPickerMode
}

@Composable
private fun SelectionActionBar(
    count: Int,
    primaryLabel: String,
    secondaryLabel: String,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClear, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Clear selection", modifier = Modifier.size(18.dp))
            }
            Text(
                text = "$count",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onPrimary) { Text(primaryLabel) }
            Button(onClick = onSecondary) { Text(secondaryLabel) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalFileRow(
    item: LocalFileItem,
    isSelected: Boolean,
    pgpEnabled: Boolean,
    canEncrypt: Boolean,
    canDecrypt: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCopyToDrive: () -> Unit,
    onMoveToDrive: () -> Unit,
    onCopyToSpecificFolder: () -> Unit,
    onEncryptOnDisk: () -> Unit,
    onDecryptCopy: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDetails: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isPgp = !item.isDirectory && PgpFileNaming.isPgpFile(item.name, item.mimeType)
    val displayTitle = PgpFileNaming.displayName(item.name, pgpEnabled)
    val (icon, tint) = fileIconForMime(item.mimeType, item.name, item.isDirectory)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isSelected) Icons.Filled.CheckCircle else icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else tint,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isPgp) {
                    Spacer(modifier = Modifier.width(6.dp))
                    PgpBadgePill()
                }
            }
            Text(
                text = if (item.isDirectory) "Folder • ${item.rootType.label}" else Formatters.formatBytes(item.sizeBytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                DropdownMenuItem(
                    text = { Text("Copy to Drive") },
                    leadingIcon = { Icon(Icons.Filled.CloudUpload, contentDescription = null) },
                    onClick = { menuExpanded = false; onCopyToDrive() },
                )
                DropdownMenuItem(
                    text = { Text("Move to Drive (Verified)") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                    onClick = { menuExpanded = false; onMoveToDrive() },
                )
                DropdownMenuItem(
                    text = { Text("Copy to Drive Folder...") },
                    leadingIcon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                    onClick = { menuExpanded = false; onCopyToSpecificFolder() },
                )
                if (pgpEnabled && !item.isDirectory && !isPgp && canEncrypt) {
                    DropdownMenuItem(
                        text = { Text("Encrypt on Disk (PGP)") },
                        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                        onClick = { menuExpanded = false; onEncryptOnDisk() },
                    )
                }
                if (isPgp && canDecrypt) {
                    DropdownMenuItem(
                        text = { Text("Decrypt Copy (PGP)") },
                        leadingIcon = { Icon(Icons.Filled.LockOpen, contentDescription = null) },
                        onClick = { menuExpanded = false; onDecryptCopy() },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Rename") },
                    leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    onClick = { menuExpanded = false; onRename() },
                )
                DropdownMenuItem(
                    text = { Text("Details") },
                    leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                    onClick = { menuExpanded = false; onDetails() },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { menuExpanded = false; onDelete() },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DriveFileRow(
    file: DriveFile,
    isSelected: Boolean,
    inTrash: Boolean,
    pgpEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDownloadCopy: () -> Unit,
    onDownloadMove: () -> Unit,
    onRename: () -> Unit,
    onMoveFolder: () -> Unit,
    onToggleStar: () -> Unit,
    onCopyInPlace: () -> Unit,
    onTrashOrDelete: () -> Unit,
    onRestore: () -> Unit,
    onDetails: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isPgp = !file.isFolder && PgpFileNaming.isPgpFile(file.name, file.mimeType)
    val displayTitle = PgpFileNaming.displayName(file.name, pgpEnabled)
    val (icon, tint) = fileIconForMime(file.mimeType, file.name, file.isFolder)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isSelected) Icons.Filled.CheckCircle else icon,
                contentDescription = null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else tint,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isPgp) {
                    Spacer(modifier = Modifier.width(6.dp))
                    PgpBadgePill()
                }
                if (file.starred) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = "Starred",
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Text(
                text = if (file.isFolder) "Folder" else Formatters.formatBytes(file.effectiveQuotaBytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "More actions")
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                if (inTrash) {
                    DropdownMenuItem(
                        text = { Text("Restore") },
                        leadingIcon = { Icon(Icons.Filled.RestoreFromTrash, contentDescription = null) },
                        onClick = { menuExpanded = false; onRestore() },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete Permanently", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Filled.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuExpanded = false; onTrashOrDelete() },
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text("Download Copy to Local") },
                        leadingIcon = { Icon(Icons.Filled.CloudDownload, contentDescription = null) },
                        onClick = { menuExpanded = false; onDownloadCopy() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move to Local (Verified)") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                        onClick = { menuExpanded = false; onDownloadMove() },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                        onClick = { menuExpanded = false; onRename() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move to Folder...") },
                        leadingIcon = { Icon(Icons.Filled.FolderOpen, contentDescription = null) },
                        onClick = { menuExpanded = false; onMoveFolder() },
                    )
                    if (!file.isFolder) {
                        DropdownMenuItem(
                            text = { Text("Duplicate in Drive") },
                            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                            onClick = { menuExpanded = false; onCopyInPlace() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (file.starred) "Remove Star" else "Add Star") },
                        leadingIcon = { Icon(if (file.starred) Icons.Filled.StarOutline else Icons.Filled.Star, contentDescription = null) },
                        onClick = { menuExpanded = false; onToggleStar() },
                    )
                    DropdownMenuItem(
                        text = { Text("Details") },
                        leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                        onClick = { menuExpanded = false; onDetails() },
                    )
                    DropdownMenuItem(
                        text = { Text("Move to Trash", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuExpanded = false; onTrashOrDelete() },
                    )
                }
            }
        }
    }
}

@Composable
private fun PgpBadgePill() {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Lock,
                contentDescription = "PGP encrypted",
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.size(10.dp),
            )
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                text = "PGP",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(88.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
    }
}
