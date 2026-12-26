package org.libredrive.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.libredrive.app.domain.model.ApiEndpointCategory
import org.libredrive.app.domain.model.CategoryUsage
import org.libredrive.app.domain.model.FileCategory
import org.libredrive.app.domain.model.SpeedSample
import org.libredrive.app.domain.model.StorageQuota
import org.libredrive.app.domain.util.Formatters
import org.libredrive.app.ui.theme.CategoryArchive
import org.libredrive.app.ui.theme.CategoryAudio
import org.libredrive.app.ui.theme.CategoryDocument
import org.libredrive.app.ui.theme.CategoryImage
import org.libredrive.app.ui.theme.CategoryOther
import org.libredrive.app.ui.theme.CategoryTrash
import org.libredrive.app.ui.theme.CategoryVideo
import org.libredrive.app.ui.theme.ChartDownload
import org.libredrive.app.ui.theme.ChartUpload
import org.libredrive.app.ui.theme.QuotaFree
import org.libredrive.app.ui.theme.QuotaOtherServices
import org.libredrive.app.ui.theme.StatusDanger
import org.libredrive.app.ui.theme.StatusHealthy
import org.libredrive.app.ui.theme.StatusWarning
import kotlin.math.max

fun categoryColor(category: FileCategory): Color = when (category) {
    FileCategory.VIDEOS -> CategoryVideo
    FileCategory.IMAGES -> CategoryImage
    FileCategory.AUDIO -> CategoryAudio
    FileCategory.DOCUMENTS -> CategoryDocument
    FileCategory.ARCHIVES -> CategoryArchive
    FileCategory.OTHER -> CategoryOther
    FileCategory.TRASH -> CategoryTrash
}

@Composable
fun TokenLifetimeGauge(
    remainingFraction: Float,
    countdownText: String,
    subtitleText: String,
    isSignedIn: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 156.dp,
) {
    val clamped = if (isSignedIn) remainingFraction.coerceIn(0f, 1f) else 0f
    val animatedFraction by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 500),
        label = "tokenGaugeSweep",
    )
    val gaugeColor = when {
        !isSignedIn -> MaterialTheme.colorScheme.outline
        clamped > 0.35f -> StatusHealthy
        clamped > 0.12f -> StatusWarning
        else -> StatusDanger
    }
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val strokeWidth = 14.dp.toPx()
            val inset = strokeWidth / 2f
            val arcSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = trackColor,
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
            )
            if (animatedFraction > 0.005f) {
                drawArc(
                    color = gaugeColor,
                    startAngle = 135f,
                    sweepAngle = 270f * animatedFraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = countdownText,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = if (isSignedIn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = gaugeColor,
            )
        }
    }
}

@Composable
fun ThroughputLineChart(
    samples: List<SpeedSample>,
    modifier: Modifier = Modifier,
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val maxSpeed = max(
        samples.maxOfOrNull { max(it.uploadBytesPerSec, it.downloadBytesPerSec) } ?: 0L,
        1024L,
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                LegendDot(color = ChartUpload, label = "Upload")
                LegendDot(color = ChartDownload, label = "Download")
            }
            Text(
                text = "Scale: ${Formatters.formatSpeed(maxSpeed)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            if (samples.isEmpty()) {
                Text(
                    text = "Transfer speeds will chart live here during uploads or downloads.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 16.dp),
                )
            } else {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (i in 0..3) {
                        val y = h * (i / 3f)
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dash,
                        )
                    }

                    val count = samples.size
                    val stepX = if (count <= 1) w else w / (count - 1).toFloat()

                    fun buildSeries(selector: (SpeedSample) -> Long, color: Color) {
                        val linePath = Path()
                        val fillPath = Path()
                        if (count == 1) {
                            val ratio = (selector(samples[0]).toDouble() / maxSpeed.toDouble()).toFloat().coerceIn(0f, 1f)
                            val y = h - (ratio * (h - 6.dp.toPx()))
                            linePath.moveTo(0f, y)
                            linePath.lineTo(w, y)
                            fillPath.moveTo(0f, h)
                            fillPath.lineTo(0f, y)
                            fillPath.lineTo(w, y)
                            fillPath.lineTo(w, h)
                            fillPath.close()
                        } else {
                            samples.forEachIndexed { idx, sample ->
                                val x = idx * stepX
                                val ratio = (selector(sample).toDouble() / maxSpeed.toDouble()).toFloat().coerceIn(0f, 1f)
                                val y = h - (ratio * (h - 6.dp.toPx()))
                                if (idx == 0) {
                                    linePath.moveTo(x, y)
                                    fillPath.moveTo(x, h)
                                    fillPath.lineTo(x, y)
                                } else {
                                    linePath.lineTo(x, y)
                                    fillPath.lineTo(x, y)
                                }
                            }
                            fillPath.lineTo((count - 1) * stepX, h)
                            fillPath.close()
                        }

                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0.02f)),
                            ),
                        )
                        drawPath(
                            path = linePath,
                            color = color,
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                        )
                    }

                    buildSeries({ it.downloadBytesPerSec }, ChartDownload)
                    buildSeries({ it.uploadBytesPerSec }, ChartUpload)
                }
            }
        }
    }
}

@Composable
fun StorageDonutChart(
    categories: List<CategoryUsage>,
    centerValueText: String,
    centerSubtitleText: String,
    modifier: Modifier = Modifier,
    size: Dp = 180.dp,
) {
    val total = categories.sumOf { it.totalBytes }.coerceAtLeast(1L).toDouble()
    val emptyColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            val strokeWidth = 22.dp.toPx()
            val inset = strokeWidth / 2f
            val arcSize = Size(this.size.width - strokeWidth, this.size.height - strokeWidth)
            val topLeft = Offset(inset, inset)

            if (categories.isEmpty()) {
                drawArc(
                    color = emptyColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = strokeWidth),
                )
            } else {
                var startAngle = -90f
                val gapDegrees = if (categories.size > 1) 2.5f else 0f
                categories.forEach { entry ->
                    val rawSweep = (entry.totalBytes.toDouble() / total * 360.0).toFloat()
                    val sweep = (rawSweep - gapDegrees).coerceAtLeast(1.5f)
                    drawArc(
                        color = categoryColor(entry.category),
                        startAngle = startAngle,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                    )
                    startAngle += rawSweep
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerValueText,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = centerSubtitleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun StackedQuotaBar(
    quota: StorageQuota,
    modifier: Modifier = Modifier,
) {
    val activeDrive = (quota.usageInDriveBytes - quota.usageInDriveTrashBytes).coerceAtLeast(0L)
    val trash = quota.usageInDriveTrashBytes.coerceAtLeast(0L)
    val otherServices = quota.otherServicesBytes.coerceAtLeast(0L)
    val free = quota.freeBytes ?: 0L
    val denominator = (quota.limitBytes ?: (activeDrive + trash + otherServices)).coerceAtLeast(1L).toFloat()

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(QuotaFree),
        ) {
            if (activeDrive > 0L) {
                Box(
                    modifier = Modifier
                        .weight((activeDrive / denominator).coerceAtLeast(0.01f))
                        .fillMaxSize()
                        .background(CategoryDocument),
                )
            }
            if (trash > 0L) {
                Box(
                    modifier = Modifier
                        .weight((trash / denominator).coerceAtLeast(0.01f))
                        .fillMaxSize()
                        .background(CategoryTrash),
                )
            }
            if (otherServices > 0L) {
                Box(
                    modifier = Modifier
                        .weight((otherServices / denominator).coerceAtLeast(0.01f))
                        .fillMaxSize()
                        .background(QuotaOtherServices),
                )
            }
            if (free > 0L && quota.limitBytes != null) {
                Box(
                    modifier = Modifier
                        .weight((free / denominator).coerceAtLeast(0.01f))
                        .fillMaxSize()
                        .background(QuotaFree),
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            LegendDot(color = CategoryDocument, label = "Drive ${Formatters.formatBytes(activeDrive)}")
            LegendDot(color = CategoryTrash, label = "Trash ${Formatters.formatBytes(trash)}")
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            LegendDot(color = QuotaOtherServices, label = "Other ${Formatters.formatBytes(otherServices)}")
            LegendDot(
                color = QuotaFree,
                label = if (quota.limitBytes != null) "Free ${Formatters.formatBytes(free)}" else "Unlimited",
            )
        }
    }
}

@Composable
fun ApiCategoryBarChart(
    callsByCategory: Map<ApiEndpointCategory, Long>,
    modifier: Modifier = Modifier,
) {
    val entries = callsByCategory.entries
        .filter { it.value > 0L }
        .sortedByDescending { it.value }
    val maxVal = entries.maxOfOrNull { it.value }?.coerceAtLeast(1L)?.toFloat() ?: 1f

    if (entries.isEmpty()) {
        Text(
            text = "No API calls recorded in this session yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { (category, count) ->
            val ratio = (count.toFloat() / maxVal).coerceIn(0.03f, 1f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = category.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(128.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(ratio)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.width(34.dp),
                )
            }
        }
    }
}

@Composable
fun LegendDot(color: Color, label: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
