package com.qrf.app.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qrf.app.capture.InMemoryReplyCache
import com.qrf.app.data.db.MessageEntity
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.data.repo.QuickThreadRuleOutcome
import com.qrf.app.data.worker.SnoozeWorker
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.triage.MediaPlaceholderDetector
import com.qrf.app.ui.components.EmptyStateCard
import com.qrf.app.ui.components.LaneBadge
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.SourceAccountBadge
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.formatFullTimestamp
import com.qrf.app.ui.theme.QrfColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun ThreadScreen(
    conversationId: Long,
    repository: MessageRepository,
    replyCache: InMemoryReplyCache,
    mutationScope: CoroutineScope,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val summary by repository.observeConversationSummary(conversationId).collectAsState(initial = null)
    val messages by repository.observeMessages(conversationId).collectAsState(initial = emptyList())

    var draftReply by rememberSaveable(conversationId) { mutableStateOf("") }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var showSnoozeDialog by remember { mutableStateOf(false) }

    val conv = summary?.conversation
    var replyAvailable by remember(conv?.sourceAccountId, conv?.threadKey) {
        mutableStateOf(
            if (conv != null) {
                replyCache.hasReply(conv.sourceAccountId, conv.threadKey)
            } else {
                false
            }
        )
    }

    LaunchedEffect(conversationId) {
        mutationScope.launch {
            runCatching {
                repository.markConversationRead(conversationId)
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    LaunchedEffect(messages.size, conv?.sourceAccountId, conv?.threadKey) {
        if (conv != null) {
            replyAvailable = replyCache.hasReply(conv.sourceAccountId, conv.threadKey)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = QrfIcons.Back,
                    contentDescription = "Back",
                    tint = QrfColors.TextPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    summary?.let { SourceAccountBadge(badge = it.sourceBadge) }
                    Text(
                        text = conv?.title ?: "Conversation",
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (summary != null) {
                    Text(
                        text = if (summary!!.conversation.laneOverridden) {
                            "${summary!!.sourceLabel} · Lane pinned manually"
                        } else {
                            summary!!.sourceLabel
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (conv != null) {
                IconButton(onClick = { showSnoozeDialog = true }) {
                    Icon(
                        imageVector = QrfIcons.Snooze,
                        contentDescription = "Snooze",
                        tint = if (conv.snoozedUntil != null && conv.snoozedUntil > System.currentTimeMillis()) {
                            QrfColors.AccentPrimary
                        } else {
                            QrfColors.TextSecondary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = {
                        mutationScope.launch {
                            runCatching {
                                repository.setConversationPinned(conv.id, !conv.pinned)
                            }.onFailure { error ->
                                if (error is CancellationException) throw error
                                statusNotice = "Unable to update pin"
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = QrfIcons.Pin,
                        contentDescription = if (conv.pinned) "Unpin" else "Pin",
                        tint = if (conv.pinned) QrfColors.AccentPrimary else QrfColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Manual lane override bar
        if (conv != null) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(Lane.entries) { lane ->
                    val selected = conv.lane == lane && conv.laneOverridden
                    FilterChip(
                        selected = selected,
                        onClick = {
                            val laneLabel = lane.name.lowercase().replaceFirstChar(Char::uppercaseChar)
                            mutationScope.launch {
                                runCatching {
                                    repository.setConversationLaneOverride(
                                        id = conv.id,
                                        lane = lane,
                                        overridden = true
                                    )
                                }.onSuccess {
                                    statusNotice = "Lane set to $laneLabel"
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to update lane"
                                }
                            }
                        },
                        label = {
                            Text(
                                text = when (lane) {
                                    Lane.URGENT -> "Urgent"
                                    Lane.WORK -> "Work"
                                    Lane.NOISE -> "Noise"
                                    Lane.DEFAULT -> "General"
                                },
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = QrfColors.Surface,
                            labelColor = QrfColors.TextSecondary,
                            selectedContainerColor = QrfColors.AccentPrimaryMuted,
                            selectedLabelColor = QrfColors.AccentPrimary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = QrfColors.Border,
                            selectedBorderColor = QrfColors.AccentPrimary.copy(alpha = 0.6f)
                        )
                    )
                }
                if (conv.laneOverridden) {
                    item {
                        FilterChip(
                            selected = false,
                            onClick = {
                                mutationScope.launch {
                                    runCatching {
                                        repository.setConversationLaneOverride(
                                            id = conv.id,
                                            lane = conv.lane,
                                            overridden = false
                                        )
                                    }.onSuccess {
                                        statusNotice = "Returned to automatic rule triage"
                                    }.onFailure { error ->
                                        if (error is CancellationException) throw error
                                        statusNotice = "Unable to reset lane"
                                    }
                                }
                            },
                            label = {
                                Text(
                                    text = "Auto",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = QrfColors.SurfaceElevated,
                                labelColor = QrfColors.TextPrimary
                            )
                        )
                    }
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            mutationScope.launch {
                                runCatching {
                                    repository.createQuickThreadRule(
                                        conversationId = conv.id,
                                        lane = Lane.URGENT,
                                        isVip = true
                                    )
                                }.onSuccess { outcome ->
                                    statusNotice = when (outcome) {
                                        QuickThreadRuleOutcome.RULE_APPLIED ->
                                            "${conv.title} marked VIP"
                                        QuickThreadRuleOutcome.LANE_ONLY_BLANK_TITLE ->
                                            "Cannot make VIP without a thread title"
                                        QuickThreadRuleOutcome.NOT_FOUND ->
                                            "Unable to mark VIP"
                                    }
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to mark VIP"
                                }
                            }
                        },
                        label = {
                            Text(
                                text = "Make VIP",
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = QrfColors.DangerSurface,
                            labelColor = QrfColors.AccentDanger
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = false,
                            borderColor = QrfColors.AccentDanger.copy(alpha = 0.45f)
                        )
                    )
                }
                item {
                    FilterChip(
                        selected = false,
                        onClick = {
                            mutationScope.launch {
                                runCatching {
                                    repository.setSourceAccountCapture(
                                        sourceAccountId = conv.sourceAccountId,
                                        enabled = false,
                                        wipeHistory = false
                                    )
                                }.onSuccess { ok ->
                                    statusNotice = if (ok) {
                                        "Muted ${summary?.sourceLabel ?: "app"} (history kept)"
                                    } else {
                                        "Unable to mute app"
                                    }
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to mute app"
                                }
                            }
                        },
                        label = {
                            Text(
                                text = "Mute this app",
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = QrfColors.SurfaceElevated,
                            labelColor = QrfColors.TextSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = false,
                            borderColor = QrfColors.Border
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        HorizontalDivider(color = QrfColors.Border)

        // Messages list
        if (messages.isEmpty()) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(16.dp)
            ) {
                EmptyStateCard(
                    title = "No messages in this thread",
                    body = "Captured messages for this conversation will appear here chronologically."
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(items = messages, key = { it.id }) { message ->
                    MessageBubbleCard(
                        message = message,
                        conversationLane = conv?.lane ?: Lane.DEFAULT,
                        onCopyOtp = { otp ->
                            copyOtpSensitive(context, otp)
                            statusNotice = "Copied OTP $otp (marked sensitive)"
                        }
                    )
                }
            }
        }

        statusNotice?.let { notice ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp),
                color = QrfColors.AccentHealthyMuted,
                border = BorderStroke(1.dp, QrfColors.AccentHealthy.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.AccentHealthy,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = QrfIcons.Close,
                        contentDescription = "Dismiss",
                        tint = QrfColors.AccentHealthy,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { statusNotice = null }
                    )
                }
            }
        }

        HorizontalDivider(color = QrfColors.Border)

        // Inline reply composer
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = QrfColors.Surface
        ) {
            if (conv != null && replyAvailable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = draftReply,
                        onValueChange = { draftReply = it },
                        placeholder = {
                            Text(
                                text = "Reply via active notification…",
                                color = QrfColors.TextSecondary,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = QrfColors.AccentPrimary,
                            unfocusedBorderColor = QrfColors.Border,
                            focusedTextColor = QrfColors.TextPrimary,
                            unfocusedTextColor = QrfColors.TextPrimary,
                            focusedContainerColor = QrfColors.Background,
                            unfocusedContainerColor = QrfColors.Background,
                            cursorColor = QrfColors.AccentPrimary
                        )
                    )
                    Button(
                        onClick = {
                            val sent = replyCache.sendReply(
                                context = context,
                                sourceAccountId = conv.sourceAccountId,
                                threadKey = conv.threadKey,
                                replyText = draftReply.trim()
                            )
                            if (sent) {
                                draftReply = ""
                                statusNotice = "Reply sent"
                            } else {
                                replyAvailable = replyCache.hasReply(conv.sourceAccountId, conv.threadKey)
                                statusNotice = "Reply unavailable — notification token expired"
                            }
                        },
                        enabled = draftReply.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = QrfColors.AccentPrimary,
                            contentColor = QrfColors.Background,
                            disabledContainerColor = QrfColors.SurfaceElevated,
                            disabledContentColor = QrfColors.TextSecondary
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = QrfIcons.Send,
                            contentDescription = "Send reply",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            } else {
                Text(
                    text = "Inline reply is available while the source notification is still active.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                )
            }
        }
    }

    if (showSnoozeDialog && conv != null) {
        SnoozePickerDialog(
            title = conv.title,
            currentlySnoozed = conv.snoozedUntil?.let { it > System.currentTimeMillis() } == true,
            onDismiss = { showSnoozeDialog = false },
            onSelectSnoozeUntil = { untilMs ->
                showSnoozeDialog = false
                mutationScope.launch {
                    runCatching {
                        repository.updateConversationSnooze(conv.id, untilMs)
                        if (untilMs != null) {
                            SnoozeWorker.schedule(appContext, conv.id, untilMs)
                        }
                    }.onSuccess {
                        statusNotice = if (untilMs != null) "Conversation snoozed" else "Snooze cleared"
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        statusNotice = "Unable to update snooze"
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageBubbleCard(
    message: MessageEntity,
    conversationLane: Lane,
    onCopyOtp: (String) -> Unit
) {
    val isDeleted = message.deletedAt != null
    val mediaTags = remember(message.text) { MediaPlaceholderDetector.detect(message.text) }
    val borderColor = when {
        isDeleted -> QrfColors.AccentDanger.copy(alpha = 0.55f)
        message.messageLane == Lane.URGENT -> QrfColors.AccentDanger.copy(alpha = 0.4f)
        else -> QrfColors.Border
    }

    QrfCard(
        containerColor = if (isDeleted) QrfColors.DangerSurface else QrfColors.Surface,
        borderColor = borderColor
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = message.sender.ifBlank { "Unknown" },
                style = MaterialTheme.typography.labelLarge,
                color = QrfColors.AccentPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (message.messageLane != conversationLane && message.messageLane != Lane.DEFAULT) {
                LaneBadge(lane = message.messageLane)
            }
            if (isDeleted) {
                StatusPill(
                    text = "Deleted",
                    textColor = QrfColors.AccentDanger,
                    backgroundColor = QrfColors.Background
                )
            }
            Text(
                text = formatFullTimestamp(message.sentAt),
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        SelectionContainer {
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = QrfColors.TextPrimary
            )
        }

        if (mediaTags.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                mediaTags.forEach { tag ->
                    StatusPill(
                        text = tag.label,
                        textColor = QrfColors.TextSecondary,
                        backgroundColor = QrfColors.SurfaceElevated,
                        borderColor = QrfColors.Border
                    )
                }
            }
        }

        if (isDeleted) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Original text preserved · retracted ${formatFullTimestamp(message.deletedAt!!)}",
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.AccentDanger
            )
        }

        val otp = message.detectedOtp
        if (!otp.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = QrfColors.AccentWarningMuted,
                border = BorderStroke(1.dp, QrfColors.AccentWarning.copy(alpha = 0.5f)),
                modifier = Modifier.clickable { onCopyOtp(otp) }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = QrfIcons.Copy,
                        contentDescription = null,
                        tint = QrfColors.AccentWarning,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Copy OTP $otp",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = QrfColors.AccentWarning
                    )
                }
            }
        }
    }
}

private fun copyOtpSensitive(context: Context, otp: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText("OTP", otp)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
