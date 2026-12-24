package com.qrf.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.theme.QrfCardShape
import com.qrf.app.ui.theme.QrfColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun QrfCard(
    modifier: Modifier = Modifier,
    containerColor: Color = QrfColors.Surface,
    borderColor: Color = QrfColors.Border,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = QrfCardShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            content = content
        )
    }
}

@Composable
fun StatusPill(
    text: String,
    textColor: Color,
    backgroundColor: Color,
    modifier: Modifier = Modifier,
    borderColor: Color = Color.Transparent
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = backgroundColor,
        border = if (borderColor != Color.Transparent) BorderStroke(1.dp, borderColor) else null
    ) {
        Text(
            text = text,
            color = textColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun SourceAccountBadge(badge: String, modifier: Modifier = Modifier) {
    StatusPill(
        text = badge,
        textColor = QrfColors.AccentPrimary,
        backgroundColor = QrfColors.AccentPrimaryMuted,
        borderColor = QrfColors.AccentPrimary.copy(alpha = 0.25f),
        modifier = modifier
    )
}

@Composable
fun LaneBadge(lane: Lane, modifier: Modifier = Modifier) {
    val (label, fg, bg) = when (lane) {
        Lane.URGENT -> Triple("Urgent", QrfColors.AccentDanger, QrfColors.DangerSurface)
        Lane.WORK -> Triple("Work", QrfColors.AccentPrimary, QrfColors.AccentPrimaryMuted)
        Lane.NOISE -> Triple("Noise", QrfColors.TextSecondary, QrfColors.SurfaceElevated)
        Lane.DEFAULT -> Triple("General", QrfColors.TextSecondary, QrfColors.SurfaceElevated)
    }
    StatusPill(text = label, textColor = fg, backgroundColor = bg, modifier = modifier)
}

@Composable
fun EmptyStateCard(
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    QrfCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = QrfColors.TextPrimary
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = QrfColors.TextSecondary
            )
        }
    }
}

fun FocusMode.displayLabel(): String = when (this) {
    FocusMode.ALL -> "Focus: All"
    FocusMode.WORK_ONLY -> "Focus: Work"
    FocusMode.URGENT_ONLY -> "Focus: Urgent"
    FocusMode.SILENT -> "Focus: Silent"
}

fun FocusMode.nextMode(): FocusMode = when (this) {
    FocusMode.ALL -> FocusMode.WORK_ONLY
    FocusMode.WORK_ONLY -> FocusMode.URGENT_ONLY
    FocusMode.URGENT_ONLY -> FocusMode.SILENT
    FocusMode.SILENT -> FocusMode.ALL
}

fun formatTimestamp(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (epochMs <= 0L) return ""
    val diffMs = (nowMs - epochMs).coerceAtLeast(0L)
    return when {
        diffMs < 60_000L -> "now"
        diffMs < 3_600_000L -> "${diffMs / 60_000L}m"
        diffMs < 86_400_000L -> "${diffMs / 3_600_000L}h"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(epochMs))
    }
}

fun formatFullTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(epochMs))
}
