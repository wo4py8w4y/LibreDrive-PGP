package org.libredrive.app.ui.storage

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.libredrive.app.domain.util.Formatters
import org.libredrive.app.security.pgp.PgpFileNaming
import org.libredrive.app.ui.components.NotConnectedCallout
import org.libredrive.app.ui.components.StackedQuotaBar
import org.libredrive.app.ui.components.StorageDonutChart
import org.libredrive.app.ui.components.categoryColor
import org.libredrive.app.ui.components.fileIconForMime

@Composable
fun StorageScreen(
    viewModel: StorageViewModel,
    onOpenSetup: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsState()
    val auth by viewModel.authState.collectAsState()
    val pgp by viewModel.pgpState.collectAsState()

    LaunchedEffect(auth.isSignedIn) {
        if (auth.isSignedIn) {
            viewModel.loadQuotaIfNeeded()
        }
    }

    LaunchedEffect(state.infoMessage, state.errorMessage) {
        state.infoMessage?.let { onShowMessage(it); viewModel.clearMessages() }
        state.errorMessage?.let { onShowMessage(it); viewModel.clearMessages() }
    }

    if (!auth.isSignedIn) {
        Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            NotConnectedCallout(
                title = "Connect Drive to inspect storage",
                message = "View your Google Drive quota, file-type breakdown, largest folders, and duplicate files.",
                onOpenSetup = onOpenSetup,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "Storage Breakdown", style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = { viewModel.refreshQuota() }, enabled = !state.isLoadingQuota) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh quota")
                }
            }
        }

        // Instant Account Quota Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Account Quota", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    val quota = state.quota
                    if (state.isLoadingQuota && quota == null) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (quota != null) {
                        val limitLabel = quota.limitBytes?.let { Formatters.formatBytes(it) } ?: "Unlimited"
                        Text(
                            text = "${Formatters.formatBytes(quota.usageBytes)} used of $limitLabel (${Formatters.formatPercent(quota.usedFraction * 100f)})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        StackedQuotaBar(quota = quota)
                    } else {
                        Text(
                            "Quota not loaded yet. Tap refresh above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    if (state.isAnalyzing) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Scanned ${state.scannedFiles} items (${Formatters.formatBytes(state.scannedBytes)})...",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                OutlinedButton(onClick = { viewModel.cancelAnalysis() }) {
                                    Text("Cancel")
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = { viewModel.startDeepAnalysis() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Filled.Analytics, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (state.breakdown == null) "Analyze Space Breakdown" else "Re-Analyze Space Breakdown")
                        }
                    }
                }
            }
        }

        val breakdown = state.breakdown
        if (breakdown != null) {
            // Donut Chart + Categories Card
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("By File Type", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${breakdown.totalFilesScanned} files",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (breakdown.scanLimitReached) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Note: Reached 50,000-file scan cap; totals reflect scanned items.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        StorageDonutChart(
                            categories = breakdown.categories,
                            centerValueText = Formatters.formatBytes(breakdown.totalBytesScanned),
                            centerSubtitleText = "Scanned Drive",
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        breakdown.categories.forEach { cat ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(categoryColor(cat.category)),
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = cat.category.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                if (cat.fileCount > 0) {
                                    Text(
                                        text = "${cat.fileCount} files",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                }
                                Text(
                                    text = "${Formatters.formatBytes(cat.totalBytes)} (${Formatters.formatPercent(cat.percentageOfTotal)})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            // Top Largest Files
            if (breakdown.topLargestFiles.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Largest Files", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.height(8.dp))
                            breakdown.topLargestFiles.forEachIndexed { idx, file ->
                                val (icon, tint) = fileIconForMime(file.mimeType, file.name, false)
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        val isPgp = PgpFileNaming.isPgpFile(file.name, file.mimeType)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = PgpFileNaming.displayName(file.name, pgp.isEnabled),
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (isPgp) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                StoragePgpBadge()
                                            }
                                        }
                                        Text(
                                            text = Formatters.formatBytes(file.effectiveQuotaBytes),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = { viewModel.trashFileToReclaimSpace(file) }) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = "Move to Trash",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                if (idx < breakdown.topLargestFiles.lastIndex) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                }
                            }
                        }
                    }
                }
            }

            // Top Folders
            if (breakdown.topFolders.isNotEmpty()) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text("Top Folders by Size", style = MaterialTheme.typography.titleMedium)
                            Spacer(modifier = Modifier.height(8.dp))
                            val maxFolder = breakdown.topFolders.maxOf { it.totalBytes }.coerceAtLeast(1L).toFloat()
                            breakdown.topFolders.forEach { folder ->
                                Column(modifier = Modifier.padding(vertical = 5.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.Filled.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = folder.folderName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            text = "${Formatters.formatBytes(folder.totalBytes)} (${folder.fileCount})",
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    LinearProgressIndicator(
                                        progress = { (folder.totalBytes / maxFolder).coerceIn(0.02f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Duplicate Files
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Exact Duplicates (MD5)", style = MaterialTheme.typography.titleMedium)
                            }
                            if (breakdown.totalReclaimableFromDuplicatesBytes > 0L) {
                                Text(
                                    text = "${Formatters.formatBytes(breakdown.totalReclaimableFromDuplicatesBytes)} reclaimable",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        if (breakdown.duplicateGroups.isEmpty()) {
                            Text(
                                "No duplicate files detected among scanned items.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            breakdown.duplicateGroups.forEach { group ->
                                Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                    Text(
                                        text = "${group.files.size} copies • ${Formatters.formatBytes(group.fileSizeBytes)} each (${Formatters.formatBytes(group.reclaimableBytes)} reclaimable)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    group.files.forEach { file ->
                                        val isPgp = PgpFileNaming.isPgpFile(file.name, file.mimeType)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "• ${PgpFileNaming.displayName(file.name, pgp.isEnabled)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (isPgp) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                StoragePgpBadge()
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (!state.isAnalyzing) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "Run 'Analyze Space Breakdown' to scan your owned Drive files for categories, top folders, largest files, and MD5 duplicates.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StoragePgpBadge() {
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
