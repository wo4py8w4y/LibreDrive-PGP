package org.libredrive.app.ui.config

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Checkbox
import org.libredrive.app.data.settings.AppSettings
import org.libredrive.app.domain.model.AuthStatus
import org.libredrive.app.domain.model.OAuthScopeOption
import org.libredrive.app.domain.model.PgpKeyMetadata
import org.libredrive.app.domain.util.CredentialsJsonParser
import org.libredrive.app.domain.util.Formatters
import org.libredrive.app.ui.components.ConfirmActionDialog
import org.libredrive.app.ui.components.SecurityBadgeChip

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConfigScreen(
    viewModel: ConfigViewModel,
    openBrowserUrl: (String) -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val auth by viewModel.authState.collectAsState()
    val pgp by viewModel.pgpState.collectAsState()
    val settings by viewModel.settings.collectAsState(initial = AppSettings())
    val uiMsg by viewModel.uiMessage.collectAsState()
    val context = LocalContext.current

    var clientIdInput by remember(auth.credentials?.clientId) {
        mutableStateOf(auth.credentials?.clientId.orEmpty())
    }
    var clientSecretInput by remember(auth.credentials?.clientSecret) {
        mutableStateOf(auth.credentials?.clientSecret.orEmpty())
    }
    var secretVisible by remember { mutableStateOf(false) }
    var showWipeConfirm by remember { mutableStateOf(false) }
    var showLicensesDialog by remember { mutableStateOf(false) }
    var showPastePublicKeyDialog by remember { mutableStateOf(false) }
    var showPasteSecretKeyDialog by remember { mutableStateOf(false) }
    var pendingSecretKeyBytes by remember { mutableStateOf<ByteArray?>(null) }
    var showUnlockPassphraseDialog by remember { mutableStateOf(false) }
    var showRemovePgpConfirm by remember { mutableStateOf(false) }
    var pgpHelpExpanded by remember { mutableStateOf(false) }

    val jsonPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            try {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                viewModel.importCredentialsJson(raw)
            } catch (e: Exception) {
                onShowMessage("Could not read JSON file: ${e.message}")
            }
        }
    }

    val pgpPublicKeyPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                viewModel.importPgpPublicKey(bytes)
            } catch (e: Exception) {
                onShowMessage("Could not read PGP public key file: ${e.message}")
            }
        }
    }

    val pgpSecretKeyPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                pendingSecretKeyBytes = bytes
            } catch (e: Exception) {
                onShowMessage("Could not read PGP secret key file: ${e.message}")
            }
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) viewModel.addSafFolder(uri)
    }

    LaunchedEffect(uiMsg.statusMessage, uiMsg.errorMessage) {
        uiMsg.statusMessage?.let { onShowMessage(it); viewModel.clearMessages() }
        uiMsg.errorMessage?.let { onShowMessage(it); viewModel.clearMessages() }
    }

    val completedStepsCount = (1..5).count { step ->
        when (step) {
            4 -> auth.credentials != null || 4 in settings.wizardCompletedSteps
            5 -> auth.isSignedIn || 5 in settings.wizardCompletedSteps
            else -> step in settings.wizardCompletedSteps
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text("Setup & Configuration", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Easy step-by-step setup so you own your credentials with zero third-party servers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Connection Status Hero Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (auth.isSignedIn) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                ),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (auth.isSignedIn) Icons.Filled.CloudDone else Icons.Filled.Lock,
                            contentDescription = null,
                            tint = if (auth.isSignedIn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (auth.status) {
                                    AuthStatus.CONNECTED -> auth.user?.displayName?.ifBlank { "Connected to Google Drive" } ?: "Connected to Google Drive"
                                    AuthStatus.AUTHORIZING -> "Waiting for browser sign-in..."
                                    AuthStatus.CONFIGURED_SIGNED_OUT -> "Ready to sign in"
                                    AuthStatus.TOKEN_EXPIRED -> "Token expired — sign in again"
                                    AuthStatus.ERROR -> "Connection issue"
                                    AuthStatus.NOT_CONFIGURED -> "Setup required"
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val sub = when {
                                auth.user?.emailAddress?.isNotBlank() == true -> auth.user?.emailAddress.orEmpty()
                                auth.lastError != null -> auth.lastError.orEmpty()
                                auth.credentials != null -> "Client ID saved securely on device"
                                else -> "Follow the 5 quick steps below to connect."
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            auth.status == AuthStatus.AUTHORIZING -> {
                                OutlinedButton(onClick = { viewModel.cancelSignIn() }) {
                                    Text("Cancel Sign-In")
                                }
                            }
                            auth.isSignedIn -> {
                                Button(
                                    onClick = { viewModel.testConnection() },
                                    enabled = !uiMsg.isTestingConnection,
                                ) {
                                    if (uiMsg.isTestingConnection) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text("Test Connection")
                                    }
                                }
                                OutlinedButton(onClick = { viewModel.signOutAndRevoke() }) {
                                    Text("Sign Out & Revoke")
                                }
                            }
                            auth.credentials != null -> {
                                Button(
                                    onClick = {
                                        viewModel.startSignIn(settings.selectedScope, openBrowserUrl)
                                    },
                                ) {
                                    Text("Sign In with Google")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Novice 5-Step Guided Setup Wizard
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Novice Setup Wizard", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "$completedStepsCount / 5 done",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { completedStepsCount / 5f },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                    )
                    Text(
                        "Why do I need my own Client ID? Free & Open Source apps don't run hidden servers or embed private keys. Creating your own free Google Desktop OAuth Client ID takes ~3 minutes and keeps your data 100% private between your phone and Google.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    HorizontalDivider()

                    WizardCheckStep(
                        stepNumber = 1,
                        title = "Create a Google Cloud Project",
                        description = "Open Google Cloud Console, click 'Select a project' → 'New Project', name it e.g. 'My LibreDrive', and click Create.",
                        done = 1 in settings.wizardCompletedSteps,
                        actionLabel = "Open Console",
                        onAction = { openBrowserUrl("https://console.cloud.google.com/projectcreate") },
                        onToggleDone = { viewModel.setWizardStep(1, it) },
                    )

                    WizardCheckStep(
                        stepNumber = 2,
                        title = "Enable the Google Drive API",
                        description = "With your new project selected, click the blue 'Enable' button on the Google Drive API page.",
                        done = 2 in settings.wizardCompletedSteps,
                        actionLabel = "Enable Drive API",
                        onAction = { openBrowserUrl("https://console.cloud.google.com/apis/library/drive.googleapis.com") },
                        onToggleDone = { viewModel.setWizardStep(2, it) },
                    )

                    WizardCheckStep(
                        stepNumber = 3,
                        title = "Configure OAuth Consent Screen",
                        description = "Choose 'External', enter an app name & your email. IMPORTANT: Under Audience / Test users, add your own Gmail address so Google allows sign-in while in Testing mode.",
                        done = 3 in settings.wizardCompletedSteps,
                        actionLabel = "Open Auth Setup",
                        onAction = { openBrowserUrl("https://console.cloud.google.com/auth/overview") },
                        onToggleDone = { viewModel.setWizardStep(3, it) },
                        warningNote = "Forgetting to add yourself as a Test User causes 'Access blocked' errors during sign-in.",
                    )

                    HorizontalDivider()

                    // Step 4: Create Desktop App OAuth client + Import JSON / manual entry
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val step4Done = auth.credentials != null || 4 in settings.wizardCompletedSteps
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (step4Done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (step4Done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("4. Create 'Desktop app' OAuth Client ID", style = MaterialTheme.typography.titleSmall)
                        }
                        Text(
                            "In Google Cloud Clients, click '+ Create client', pick Application type: 'Desktop app', then download the JSON file or paste the Client ID below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { openBrowserUrl("https://console.cloud.google.com/auth/clients") },
                            ) {
                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Open Clients")
                            }
                            Button(
                                onClick = { jsonPicker.launch(arrayOf("application/json", "*/*")) },
                            ) {
                                Icon(Icons.Filled.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Import JSON")
                            }
                        }

                        OutlinedTextField(
                            value = clientIdInput,
                            onValueChange = { clientIdInput = it },
                            label = { Text("OAuth Client ID") },
                            placeholder = { Text("123456-abc.apps.googleusercontent.com") },
                            singleLine = true,
                            isError = clientIdInput.isNotEmpty() && !CredentialsJsonParser.isValidClientId(clientIdInput),
                            supportingText = {
                                if (clientIdInput.isNotEmpty() && !CredentialsJsonParser.isValidClientId(clientIdInput)) {
                                    Text("Must end with .apps.googleusercontent.com")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = clientSecretInput,
                            onValueChange = { clientSecretInput = it },
                            label = { Text("Client Secret (Optional)") },
                            placeholder = { Text("Leave blank for PKCE-only clients") },
                            singleLine = true,
                            visualTransformation = if (secretVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { secretVisible = !secretVisible }) {
                                    Icon(
                                        imageVector = if (secretVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (secretVisible) "Hide secret" else "Show secret",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        uiMsg.lastCredentialsError?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                        }

                        Button(
                            onClick = { viewModel.saveManualCredentials(clientIdInput, clientSecretInput) },
                            enabled = CredentialsJsonParser.isValidClientId(clientIdInput),
                        ) {
                            Text("Save Credentials Securely")
                        }
                    }

                    HorizontalDivider()

                    // Step 5: Pick scope & Sign In
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val step5Done = auth.isSignedIn
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (step5Done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (step5Done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("5. Choose Access Scope & Sign In", style = MaterialTheme.typography.titleSmall)
                        }
                        OAuthScopeOption.entries.forEach { option ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.setScope(option) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = settings.selectedScope == option,
                                    onClick = { viewModel.setScope(option) },
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Column {
                                    Text(option.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(option.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Button(
                            onClick = { viewModel.startSignIn(settings.selectedScope, openBrowserUrl) },
                            enabled = auth.credentials != null && auth.status != AuthStatus.AUTHORIZING,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (auth.isSignedIn) "Re-Authorize with Google (PKCE)" else "Sign In with Google (PKCE)",
                            )
                        }
                    }
                }
            }
        }

        // Transfer & Storage Preferences Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Transfer & Storage Settings", style = MaterialTheme.typography.titleMedium)

                    Column {
                        Text("Upload Chunk Size (Resumable)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Larger chunks are faster on Wi-Fi; smaller chunks recover faster on spotty mobile networks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppSettings.AVAILABLE_CHUNK_SIZES.forEach { size ->
                                FilterChip(
                                    selected = settings.chunkSizeBytes == size,
                                    onClick = { viewModel.setChunkSize(size) },
                                    label = { Text(Formatters.formatBytes(size.toLong())) },
                                )
                            }
                        }
                    }

                    SwitchSettingRow(
                        title = "Verify MD5 Checksum Before Move Deletes",
                        subtitle = "Ensures uploaded/downloaded copy matches byte-for-byte before removing source file.",
                        checked = settings.verifyChecksumOnMove,
                        onCheckedChange = { viewModel.setVerifyChecksum(it) },
                    )

                    SwitchSettingRow(
                        title = "Send to Drive Trash on Move-to-Local",
                        subtitle = "Safer than permanent deletion when moving files off Google Drive.",
                        checked = settings.trashOnDriveMove,
                        onCheckedChange = { viewModel.setTrashOnMove(it) },
                    )

                    SwitchSettingRow(
                        title = "Wi-Fi Only Transfers",
                        subtitle = "Block uploads and downloads on metered mobile networks.",
                        checked = settings.wifiOnlyTransfers,
                        onCheckedChange = { viewModel.setWifiOnly(it) },
                    )

                    Column {
                        Text("Proactive Token Refresh Buffer", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Automatically refresh OAuth access token this long before it expires.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppSettings.AVAILABLE_REFRESH_BUFFERS.forEach { sec ->
                                FilterChip(
                                    selected = settings.tokenRefreshBufferSeconds == sec,
                                    onClick = { viewModel.setRefreshBuffer(sec) },
                                    label = { Text("${sec / 60}m") },
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // Linked SAF folders
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Linked Local Folders (SAF)", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { safFolderLauncher.launch(null) }) { Text("+ Add") }
                    }
                    if (settings.safTreeUris.isEmpty()) {
                        Text(
                            "No external folders linked yet. Tap '+ Add' to grant scoped access to Downloads, DCIM, or Documents.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        settings.safTreeUris.forEach { uriStr ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = Uri.parse(uriStr).lastPathSegment ?: uriStr,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { viewModel.removeSafFolder(uriStr) }) {
                                    Icon(Icons.Filled.Delete, contentDescription = "Unlink folder", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        OutlinedButton(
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
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Optional: Manage All-Files Storage Permission")
                        }
                    }
                }
            }
        }

        // Optional PGP Encryption Card (User-Supplied Keys)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("PGP Encryption (Optional)", style = MaterialTheme.typography.titleMedium)
                        }
                        if (pgp.isEnabled && pgp.isReadyToEncrypt) {
                            SecurityBadgeChip("Active")
                        }
                    }

                    Text(
                        "Supply your own OpenPGP key to transparently encrypt files written to disk and files in transit to Google Drive (AES-256 + MDC integrity). LibreDrive never generates PGP keys inside the app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    SwitchSettingRow(
                        title = "Enable PGP Encryption",
                        subtitle = if (pgp.isReadyToEncrypt) {
                            "Encrypted files appear seamlessly with a PGP badge."
                        } else {
                            "Import a public key below to turn on encryption."
                        },
                        checked = pgp.isEnabled,
                        onCheckedChange = { viewModel.setPgpEnabled(it) },
                    )

                    if (pgp.isEnabled || pgp.publicKeyMeta != null) {
                        SwitchSettingRow(
                            title = "Encrypt Files Written to Local Disk",
                            subtitle = "Streams downloads straight into OpenPGP ciphertext so plaintext never touches disk.",
                            checked = pgp.encryptLocalDiskWrites,
                            onCheckedChange = { viewModel.setPgpEncryptDiskWrites(it) },
                        )
                        SwitchSettingRow(
                            title = "Encrypt Uploads in Transit & on Drive",
                            subtitle = "Encrypts local files before uploading to Google Drive (skips already-encrypted .pgp files).",
                            checked = pgp.encryptUploadsInTransit,
                            onCheckedChange = { viewModel.setPgpEncryptInTransit(it) },
                        )
                    }

                    HorizontalDivider()

                    // Public Key Section
                    Text("Public Key (Required for Encryption)", style = MaterialTheme.typography.titleSmall)
                    val pubMeta = pgp.publicKeyMeta
                    if (pubMeta != null) {
                        PgpKeyMetadataCard(meta = pubMeta, label = "Encryption Key")
                    } else {
                        Text(
                            "No public key imported yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { pgpPublicKeyPicker.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Filled.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Import Key File")
                        }
                        OutlinedButton(onClick = { showPastePublicKeyDialog = true }) {
                            Text("Paste Key")
                        }
                    }

                    HorizontalDivider()

                    // Secret Key Section (Optional)
                    Text("Secret Key (Optional — for Decryption)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Only needed if you want LibreDrive PGP to decrypt files on-device. You can decrypt elsewhere using GnuPG/OpenKeychain with just the public key above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val secMeta = pgp.secretKeyMeta
                    if (secMeta != null) {
                        PgpKeyMetadataCard(meta = secMeta, label = "Decryption Key")
                        val unlockStatus = when {
                            pgp.hasSessionPassphrase -> "Unlocked for this session"
                            pgp.hasStoredPassphrase -> "Passphrase stored in Android Keystore"
                            pgp.isReadyToDecrypt -> "Unlocked (no passphrase)"
                            else -> "Locked — enter passphrase to decrypt"
                        }
                        Text(
                            text = unlockStatus,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (pgp.isReadyToDecrypt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = { pgpSecretKeyPicker.launch(arrayOf("*/*")) }) {
                            Text("Import Secret Key")
                        }
                        OutlinedButton(onClick = { showPasteSecretKeyDialog = true }) {
                            Text("Paste Secret")
                        }
                        if (secMeta != null) {
                            when {
                                !pgp.isReadyToDecrypt -> {
                                    Button(onClick = { showUnlockPassphraseDialog = true }) {
                                        Icon(Icons.Filled.LockOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Unlock")
                                    }
                                }
                                pgp.hasStoredPassphrase -> {
                                    OutlinedButton(onClick = { viewModel.forgetStoredPgpPassphrase() }) {
                                        Text("Forget Passphrase")
                                    }
                                }
                                pgp.hasSessionPassphrase -> {
                                    OutlinedButton(onClick = { viewModel.lockPgpPassphrase() }) {
                                        Text("Lock Session")
                                    }
                                }
                            }
                        }
                    }

                    if (pubMeta != null || secMeta != null) {
                        TextButton(
                            onClick = { showRemovePgpConfirm = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text("Remove PGP Keys")
                        }
                    }

                    // Expandable novice guide
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { pgpHelpExpanded = !pgpHelpExpanded }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "How to export your own PGP key",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Icon(
                            imageVector = if (pgpHelpExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    if (pgpHelpExpanded) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("• GnuPG CLI (public): gpg --armor --export you@example.com > pubkey.asc", style = MaterialTheme.typography.bodySmall)
                                Text("• GnuPG CLI (secret): gpg --armor --export-secret-keys you@example.com > seckey.asc", style = MaterialTheme.typography.bodySmall)
                                Text("• Android / Desktop: Export your .asc key from OpenKeychain or Kleopatra and import it here.", style = MaterialTheme.typography.bodySmall)
                                Text("Tip: Keep your secret key backed up safely offline.", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
        }

        // Security & FOSS Verification Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Security & 100% FOSS", style = MaterialTheme.typography.titleMedium)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SecurityBadgeChip(if (auth.isHardwareBackedKeystore) "Hardware Keystore" else "Android Keystore AES-256")
                        SecurityBadgeChip("OAuth PKCE S256")
                        SecurityBadgeChip("OpenPGP AES-256")
                        SecurityBadgeChip("No Play Services")
                        SecurityBadgeChip("allowBackup=false")
                        SecurityBadgeChip("TLS-Only")
                        SecurityBadgeChip("GPL-3.0")
                    }
                    Text(
                        "LibreDrive PGP contains zero analytics, zero crash-reporting SDKs, zero ads, and zero proprietary blobs. Every dependency is Apache-2.0, MIT-style (Bouncy Castle), or FOSS.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showLicensesDialog = true }) {
                            Text("FOSS Licenses")
                        }
                        OutlinedButton(
                            onClick = { showWipeConfirm = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text("Wipe All Data")
                        }
                    }
                }
            }
        }
    }

    if (showWipeConfirm) {
        ConfirmActionDialog(
            title = "Wipe all credentials, PGP keys & settings?",
            message = "LibreDrive PGP will request token revocation from Google, delete your encrypted Client ID, OAuth tokens, and imported PGP keys from Android Keystore storage, and reset all preferences.",
            confirmLabel = "Wipe Everything",
            isDestructive = true,
            onDismiss = { showWipeConfirm = false },
            onConfirm = {
                viewModel.wipeAllCredentialsAndData()
                showWipeConfirm = false
            },
        )
    }

    if (showRemovePgpConfirm) {
        ConfirmActionDialog(
            title = "Remove imported PGP keys?",
            message = "PGP encryption will be turned off and your stored public/secret keys (and any remembered passphrase) will be deleted from this device. Files already encrypted on Drive or disk are not modified.",
            confirmLabel = "Remove Keys",
            isDestructive = true,
            onDismiss = { showRemovePgpConfirm = false },
            onConfirm = {
                viewModel.removePgpKeys()
                showRemovePgpConfirm = false
            },
        )
    }

    if (showPastePublicKeyDialog) {
        PasteKeyDialog(
            title = "Paste OpenPGP Public Key",
            placeholder = "-----BEGIN PGP PUBLIC KEY BLOCK-----\n...",
            onDismiss = { showPastePublicKeyDialog = false },
            onConfirm = { text ->
                viewModel.importPgpPublicKey(text.toByteArray(Charsets.UTF_8))
                showPastePublicKeyDialog = false
            },
        )
    }

    if (showPasteSecretKeyDialog) {
        PasteKeyDialog(
            title = "Paste OpenPGP Secret Key",
            placeholder = "-----BEGIN PGP PRIVATE KEY BLOCK-----\n...",
            onDismiss = { showPasteSecretKeyDialog = false },
            onConfirm = { text ->
                pendingSecretKeyBytes = text.toByteArray(Charsets.UTF_8)
                showPasteSecretKeyDialog = false
            },
        )
    }

    pendingSecretKeyBytes?.let { secretBytes ->
        PassphraseDialog(
            title = "Import Secret Key Passphrase",
            message = "Enter your key's passphrase (leave blank if the key has no passphrase).",
            allowEmpty = true,
            initialRemember = pgp.storePassphraseInKeystore,
            onDismiss = { pendingSecretKeyBytes = null },
            onConfirm = { passphrase, remember ->
                viewModel.importPgpSecretKey(
                    rawBytes = secretBytes,
                    passphrase = passphrase.takeIf { it.isNotEmpty() },
                    rememberPassphraseInKeystore = remember,
                )
                pendingSecretKeyBytes = null
            },
        )
    }

    if (showUnlockPassphraseDialog) {
        PassphraseDialog(
            title = "Unlock PGP Secret Key",
            message = "Enter the passphrase to unlock decryption for this session (optionally store encrypted in Android Keystore).",
            allowEmpty = false,
            initialRemember = pgp.storePassphraseInKeystore,
            onDismiss = { showUnlockPassphraseDialog = false },
            onConfirm = { passphrase, remember ->
                viewModel.unlockPgpPassphrase(passphrase, remember)
                showUnlockPassphraseDialog = false
            },
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Open Source Licenses") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("LibreDrive PGP — GNU GPL v3.0", style = MaterialTheme.typography.titleSmall)
                    Text("• AndroidX Core / Activity / Lifecycle / Navigation / DataStore / Browser / DocumentFile (Apache-2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Jetpack Compose & Material 3 (Apache-2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• OkHttp 4.12 (Apache-2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Kotlinx Coroutines & Serialization (Apache-2.0)", style = MaterialTheme.typography.bodySmall)
                    Text("• Bouncy Castle bcprov / bcutil / bcpg 1.80 (MIT-style Bouncy Castle License)", style = MaterialTheme.typography.bodySmall)
                    Text("Zero Google Play Services or proprietary libraries.", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun PgpKeyMetadataCard(meta: PgpKeyMetadata, label: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(meta.primaryUserId, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text("${meta.algorithmName} ${meta.bitStrength}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                text = "$label • ID: ${meta.keyIdHex}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = meta.formattedFingerprint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (meta.isExpired) {
                Text("Warning: This key is expired.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun PasteKeyDialog(
    title: String,
    placeholder: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(placeholder) },
                minLines = 5,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank()) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun PassphraseDialog(
    title: String,
    message: String,
    allowEmpty: Boolean,
    initialRemember: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (CharArray, Boolean) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    var rememberInKeystore by remember { mutableStateOf(initialRemember) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message, style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Passphrase") },
                    singleLine = true,
                    visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { visible = !visible }) {
                            Icon(
                                imageVector = if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (visible) "Hide passphrase" else "Show passphrase",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { rememberInKeystore = !rememberInKeystore },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = rememberInKeystore, onCheckedChange = { rememberInKeystore = it })
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remember passphrase in Android Keystore", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val chars = passphrase.toCharArray()
                    passphrase = ""
                    onConfirm(chars, rememberInKeystore)
                },
                enabled = allowEmpty || passphrase.isNotEmpty(),
            ) {
                Text("Continue")
            }
        },
        dismissButton = {
            TextButton(onClick = { passphrase = ""; onDismiss() }) { Text("Cancel") }
        },
    )
}

@Composable
private fun WizardCheckStep(
    stepNumber: Int,
    title: String,
    description: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    onToggleDone: (Boolean) -> Unit,
    warningNote: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleDone(!done) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = if (done) "Step done" else "Mark step done",
                tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "$stepNumber. $title",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (warningNote != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = warningNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onAction) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(actionLabel)
            }
            TextButton(onClick = { onToggleDone(!done) }) {
                Text(if (done) "Unmark" else "Mark Done")
            }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
