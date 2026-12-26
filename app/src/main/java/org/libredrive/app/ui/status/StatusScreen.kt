package org.libredrive.app.ui.status

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.libredrive.app.domain.model.ApiCallRecord
import org.libredrive.app.domain.model.TransferStatus
import org.libredrive.app.domain.model.TransferTask
import org.libredrive.app.domain.util.Formatters
import org.libredrive.app.ui.components.ApiCategoryBarChart
import org.libredrive.app.ui.components.SecurityBadgeChip
import org.libredrive.app.ui.components.ThroughputLineChart
import org.libredrive.app.ui.components.TokenLifetimeGauge
import org.libredrive.app.ui.theme.StatusDanger
import org.libredrive.app.ui.theme.StatusHealthy

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatusScreen(
    viewModel: StatusViewModel,
    onShowMessage: (String) -> Unit,
) {
    val telemetry by viewModel.telemetry.collectAsState()
    val auth by viewModel.authState.collectAsState()
    val pgp by viewModel.pgpState.collectAsState()
    val transfers by viewModel.transfers.collectAsState()
    val extras by viewModel.extras.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(extras.message, extras.errorMessage) {
        extras.message?.let { onShowMessage(it); viewModel.clearMessages() }
        extras.errorMessage?.let { onShowMessage(it); viewModel.clearMessages() }
    }

    val tokenBundle = auth.tokenBundle
    val remainingSec = tokenBundle?.remainingSeconds(extras.nowEpochMs) ?: 0L
    val remainingFraction = tokenBundle?.remainingFraction(extras.nowEpochMs) ?: 0f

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
                Text("Status & Telemetry", style = MaterialTheme.typography.headlineSmall)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Wifi, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(extras.networkLabel, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        // Token Lifetime Visual Card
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
                    Text(
                        text = "OAuth Token Lifetime",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.align(Alignment.Start),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    TokenLifetimeGauge(
                        remainingFraction = remainingFraction,
                        countdownText = if (tokenBundle != null) Formatters.formatDuration(remainingSec) else "--:--",
                        subtitleText = when {
                            tokenBundle == null -> "Signed Out"
                            remainingSec == 0L -> "Expired"
                            remainingSec < 300L -> "Expiring Soon"
                            else -> "Active"
                        },
                        isSignedIn = tokenBundle != null,
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    if (tokenBundle != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                        ) {
                            KpiCell(
                                label = "Issued",
                                value = Formatters.formatRelativeTime(tokenBundle.issuedAtEpochMs, extras.nowEpochMs),
                            )
                            KpiCell(
                                label = "Refresh Token",
                                value = if (auth.hasRefreshToken) "Present" else "Missing",
                            )
                            KpiCell(
                                label = "Refreshes",
                                value = telemetry.tokenRefreshCount.toString(),
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { viewModel.refreshTokenNow() },
                            enabled = !auth.isRefreshingToken && auth.hasRefreshToken,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (auth.isRefreshingToken) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Refresh Token Now")
                            }
                        }
                    } else {
                        Text(
                            "Sign in via the Setup tab to monitor live token lifetime and automatic renewal.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SecurityBadgeChip("PKCE S256")
                        SecurityBadgeChip(if (auth.isHardwareBackedKeystore) "Hardware Keystore" else "AES-256-GCM")
                        if (pgp.isEnabled && pgp.isReadyToEncrypt) {
                            SecurityBadgeChip("PGP AES-256 + MDC")
                        }
                        SecurityBadgeChip("TLS-Only")
                        SecurityBadgeChip("FOSS GPL-3.0")
                    }
                }
            }
        }

        // Copying Speed & Connection Throughput Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Connection & Copying Speed", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    ThroughputLineChart(samples = telemetry.speedHistory)
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        KpiCell("Upload Now", Formatters.formatSpeed(telemetry.currentUploadBps))
                        KpiCell("Download Now", Formatters.formatSpeed(telemetry.currentDownloadBps))
                        KpiCell("Peak Up", Formatters.formatSpeed(telemetry.peakUploadBps))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        KpiCell("Avg Up", Formatters.formatSpeed(telemetry.avgUploadBps))
                        KpiCell("Total Sent", Formatters.formatBytes(telemetry.totalUploadedBytes))
                        KpiCell("Total Recv", Formatters.formatBytes(telemetry.totalDownloadedBytes))
                    }
                }
            }
        }

        // Active & Recent Transfers
        if (transfers.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Transfers (${transfers.size})", style = MaterialTheme.typography.titleMedium)
                    if (transfers.any { it.status.isTerminal }) {
                        TextButton(onClick = { viewModel.clearFinishedTransfers() }) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear finished")
                        }
                    }
                }
            }
            items(transfers.take(8), key = { it.id }) { task ->
                TransferTaskCard(
                    task = task,
                    onCancel = { viewModel.cancelTransfer(task.id) },
                )
            }
        }

        // API Calls Telemetry Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("API Calls Telemetry", style = MaterialTheme.typography.titleMedium)
                        Row {
                            IconButton(
                                onClick = {
                                    val summary = viewModel.exportTelemetrySummary()
                                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cb.setPrimaryClip(ClipData.newPlainText("LibreDrive Telemetry", summary))
                                    onShowMessage("Copied sanitized telemetry JSON (no tokens or secrets).")
                                },
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "Copy telemetry summary", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { viewModel.resetTelemetry() }) {
                                Icon(Icons.Filled.RestartAlt, contentDescription = "Reset telemetry", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        KpiCell("Total", telemetry.totalApiCalls.toString())
                        KpiCell("Calls/min", telemetry.callsLastMinute.toString())
                        KpiCell("Success", Formatters.formatPercent(telemetry.successRatePercent))
                        KpiCell("P95 ms", "${telemetry.p95LatencyMs}ms")
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    ApiCategoryBarChart(callsByCategory = telemetry.callsByCategory)
                }
            }
        }

        // Recent sanitized API log
        if (telemetry.recentCalls.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Recent API Requests (Sanitized)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Query parameters, auth codes, and tokens are stripped before recording.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        telemetry.recentCalls.take(15).forEachIndexed { idx, record ->
                            ApiCallLogRow(record = record, nowMs = extras.nowEpochMs)
                            if (idx < minOf(14, telemetry.recentCalls.lastIndex)) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            }
                        }
                    }
                }
            }
        } else {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("Recent API Requests (Sanitized)", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            "No API calls recorded yet in this session.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KpiCell(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun TransferTaskCard(task: TransferTask, onCancel: () -> Unit) {
    val etaSec = if (task.status == TransferStatus.RUNNING) {
        Formatters.estimateEtaSeconds((task.totalBytes - task.bytesTransferred).coerceAtLeast(0L), task.currentBytesPerSec)
    } else {
        null
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${task.direction.label} • ${task.operation.label}: ${task.fileName}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (task.isPgpProtected) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                            ) {
                                Text(
                                    text = "PGP",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = buildString {
                            append(task.status.label)
                            if (task.status == TransferStatus.RUNNING) {
                                append(" • ${Formatters.formatSpeed(task.currentBytesPerSec)}")
                                if (etaSec != null) append(" • ETA ${Formatters.formatDuration(etaSec)}")
                            } else if (task.errorMessage != null) {
                                append(" • ${task.errorMessage}")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (task.status == TransferStatus.FAILED) StatusDanger else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                if (task.status.isActive) {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Filled.Close, contentDescription = "Cancel", modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (task.status.isActive) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { task.progressFraction },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                )
            }
        }
    }
}

@Composable
private fun ApiCallLogRow(record: ApiCallRecord, nowMs: Long) {
    val badgeColor = if (record.isSuccess) StatusHealthy else StatusDanger
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(badgeColor.copy(alpha = 0.14f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Text(
                text = if (record.statusCode > 0) record.statusCode.toString() else "ERR",
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${record.method} ${record.sanitizedPath}",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${record.category.displayName} • ${Formatters.formatRelativeTime(record.timestampMs, nowMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "${record.latencyMs}ms",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
