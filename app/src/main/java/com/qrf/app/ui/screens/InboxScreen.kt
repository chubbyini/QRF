package com.qrf.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.qrf.app.capture.HealthStatus
import com.qrf.app.capture.NotificationHealthMonitor
import com.qrf.app.capture.QrfNotificationListenerService
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.data.repo.QuickThreadRuleOutcome
import com.qrf.app.data.worker.SitrepSummary
import com.qrf.app.data.worker.SnoozeWorker
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.triage.MediaPlaceholderDetector
import com.qrf.app.ui.components.EmptyStateCard
import com.qrf.app.ui.components.LaneBadge
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.SourceAccountBadge
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.displayLabel
import com.qrf.app.ui.components.formatFullTimestamp
import com.qrf.app.ui.components.formatTimestamp
import com.qrf.app.ui.components.nextMode
import com.qrf.app.ui.theme.QrfColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Calendar

private enum class InboxFilter(val label: String) {
    ALL("All"),
    URGENT("Urgent"),
    WORK("Work"),
    NOISE("Noise")
}

@Composable
fun InboxScreen(
    repository: MessageRepository,
    preferences: QrfPreferences,
    mutationScope: CoroutineScope,
    onOpenThread: (Long) -> Unit,
    modifier: Modifier = Modifier,
    latestSitrep: SitrepSummary? = null,
    onDismissSitrep: () -> Unit = {},
    healthStatus: HealthStatus? = null,
    onRefreshHealth: () -> Unit = {}
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val conversations by repository.observeConversations().collectAsState(initial = emptyList())
    val settings by preferences.settings.collectAsState()
    var selectedFilter by rememberSaveable { mutableStateOf(InboxFilter.ALL) }
    var snoozeTarget by remember { mutableStateOf<ConversationSummary?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    val nowMs = System.currentTimeMillis()
    val filtered = remember(conversations, selectedFilter) {
        when (selectedFilter) {
            InboxFilter.ALL -> conversations
            InboxFilter.URGENT -> conversations.filter {
                it.conversation.lane == Lane.URGENT ||
                    (!it.conversation.laneOverridden && it.hasUrgentMessage)
            }
            InboxFilter.WORK -> conversations.filter { it.conversation.lane == Lane.WORK }
            InboxFilter.NOISE -> conversations.filter { it.conversation.lane == Lane.NOISE }
        }
    }
    val totalUnread = remember(conversations) {
        conversations.sumOf { it.conversation.unreadCount }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = "Inbox",
                    style = MaterialTheme.typography.headlineMedium,
                    color = QrfColors.TextPrimary
                )
                Text(
                    text = if (totalUnread == 0) {
                        "All caught up · offline"
                    } else {
                        "$totalUnread unread across ${conversations.size} threads"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
            FocusModePill(
                focusMode = settings.focusMode,
                onClick = { preferences.focusMode = settings.focusMode.nextMode() }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(InboxFilter.entries) { filter ->
                val selected = filter == selectedFilter
                FilterChip(
                    selected = selected,
                    onClick = { selectedFilter = filter },
                    label = {
                        Text(
                            text = filter.label,
                            style = MaterialTheme.typography.labelLarge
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
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (healthStatus != null && (!healthStatus.listenerConnected || !healthStatus.listenerBound)) {
            val needsGrant = !healthStatus.listenerConnected
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(10.dp),
                color = QrfColors.AccentWarningMuted,
                border = BorderStroke(1.dp, QrfColors.AccentWarning.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (needsGrant) {
                            "Notification access is off"
                        } else {
                            "Notification listener paused by OS"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.AccentWarning,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = {
                            if (needsGrant) {
                                runCatching {
                                    context.startActivity(
                                        NotificationHealthMonitor.notificationListenerSettingsIntent()
                                    )
                                }
                            } else {
                                QrfNotificationListenerService.requestRebindIfEnabled(appContext)
                                onRefreshHealth()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (needsGrant) "Grant Notification Access" else "Reconnect Listener",
                            style = MaterialTheme.typography.labelLarge,
                            color = QrfColors.AccentPrimary
                        )
                    }
                }
            }
        }

        statusNotice?.let { notice ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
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

        if (latestSitrep != null) {
            DailySitrepCard(
                summary = latestSitrep,
                onDismiss = onDismissSitrep
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (filtered.isEmpty()) {
            EmptyStateCard(
                title = if (conversations.isEmpty()) {
                    "No messages captured yet"
                } else {
                    "No ${selectedFilter.label.lowercase()} threads"
                },
                body = if (conversations.isEmpty()) {
                    "Enable Notification access in Rules → Health check. New messages from WhatsApp, Slack, and other apps will show up here offline."
                } else {
                    "Threads routed to ${selectedFilter.label} will appear here automatically as notifications arrive."
                }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(
                    items = filtered,
                    key = { it.conversation.id }
                ) { summary ->
                    ConversationCard(
                        summary = summary,
                        nowMs = nowMs,
                        onClick = { onOpenThread(summary.conversation.id) },
                        onTogglePin = {
                            mutationScope.launch {
                                runCatching {
                                    repository.setConversationPinned(
                                        summary.conversation.id,
                                        !summary.conversation.pinned
                                    )
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to update pin"
                                }
                            }
                        },
                        onSnoozeClick = { snoozeTarget = summary },
                        onAlwaysLane = { lane ->
                            mutationScope.launch {
                                val laneName = lane.name.lowercase().replaceFirstChar(Char::uppercaseChar)
                                runCatching {
                                    repository.createQuickThreadRule(
                                        conversationId = summary.conversation.id,
                                        lane = lane,
                                        isVip = false
                                    )
                                }.onSuccess { outcome ->
                                    statusNotice = when (outcome) {
                                        QuickThreadRuleOutcome.RULE_APPLIED ->
                                            "Always $laneName for ${summary.conversation.title}"
                                        QuickThreadRuleOutcome.LANE_ONLY_BLANK_TITLE ->
                                            "Moved to $laneName (no title for rule)"
                                        QuickThreadRuleOutcome.NOT_FOUND ->
                                            "Unable to update rule"
                                    }
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to update rule"
                                }
                            }
                        },
                        onMakeVip = {
                            mutationScope.launch {
                                runCatching {
                                    repository.createQuickThreadRule(
                                        conversationId = summary.conversation.id,
                                        lane = Lane.URGENT,
                                        isVip = true
                                    )
                                }.onSuccess { outcome ->
                                    statusNotice = when (outcome) {
                                        QuickThreadRuleOutcome.RULE_APPLIED ->
                                            "${summary.conversation.title} marked VIP"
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
                        onMuteApp = {
                            mutationScope.launch {
                                runCatching {
                                    repository.setSourceAccountCapture(
                                        sourceAccountId = summary.conversation.sourceAccountId,
                                        enabled = false,
                                        wipeHistory = false
                                    )
                                }.onSuccess { ok ->
                                    statusNotice = if (ok) {
                                        "Muted ${summary.sourceLabel} (history kept)"
                                    } else {
                                        "Unable to mute app"
                                    }
                                }.onFailure { error ->
                                    if (error is CancellationException) throw error
                                    statusNotice = "Unable to mute app"
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    val target = snoozeTarget
    if (target != null) {
        SnoozePickerDialog(
            title = target.conversation.title,
            currentlySnoozed = target.conversation.snoozedUntil?.let { it > nowMs } == true,
            onDismiss = { snoozeTarget = null },
            onSelectSnoozeUntil = { untilMs ->
                snoozeTarget = null
                mutationScope.launch {
                    runCatching {
                        repository.updateConversationSnooze(target.conversation.id, untilMs)
                        if (untilMs != null) {
                            SnoozeWorker.schedule(appContext, target.conversation.id, untilMs)
                        }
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
private fun DailySitrepCard(
    summary: SitrepSummary,
    onDismiss: () -> Unit
) {
    QrfCard(
        borderColor = QrfColors.AccentPrimary.copy(alpha = 0.45f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Daily SITREP",
                    style = MaterialTheme.typography.titleMedium,
                    color = QrfColors.TextPrimary
                )
                Text(
                    text = formatFullTimestamp(summary.generatedAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = QrfColors.TextSecondary
                )
            }
            TextButton(
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "Dismiss",
                    color = QrfColors.TextSecondary,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (summary.unreadUrgent > 0) {
                StatusPill(
                    text = "${summary.unreadUrgent} Urgent",
                    textColor = QrfColors.AccentDanger,
                    backgroundColor = QrfColors.DangerSurface
                )
            }
            if (summary.unreadWork > 0) {
                StatusPill(
                    text = "${summary.unreadWork} Work",
                    textColor = QrfColors.AccentPrimary,
                    backgroundColor = QrfColors.AccentPrimaryMuted
                )
            }
            if (summary.unreadNoise > 0) {
                StatusPill(
                    text = "${summary.unreadNoise} Noise",
                    textColor = QrfColors.TextSecondary,
                    backgroundColor = QrfColors.SurfaceElevated
                )
            }
            if (summary.unreadDefault > 0 || summary.totalUnread == 0) {
                StatusPill(
                    text = if (summary.totalUnread == 0) "0 unread" else "${summary.unreadDefault} General",
                    textColor = QrfColors.TextSecondary,
                    backgroundColor = QrfColors.SurfaceElevated
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        val deletedLabel = if (summary.deletedLast24h == 1) "1 Deleted Message" else "${summary.deletedLast24h} Deleted Messages"
        val callsLabel = if (summary.screenedCallsLast24h == 1) "1 Screened Call" else "${summary.screenedCallsLast24h} Screened Calls"
        Text(
            text = "Last 24h: $deletedLabel · $callsLabel",
            style = MaterialTheme.typography.bodyMedium,
            color = QrfColors.TextSecondary
        )
    }
}

@Composable
private fun FocusModePill(
    focusMode: FocusMode,
    onClick: () -> Unit
) {
    val active = focusMode != FocusMode.ALL
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (active) QrfColors.AccentPrimaryMuted else QrfColors.Surface,
        border = BorderStroke(
            1.dp,
            if (active) QrfColors.AccentPrimary.copy(alpha = 0.6f) else QrfColors.Border
        ),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = focusMode.displayLabel(),
            style = MaterialTheme.typography.labelLarge,
            color = if (active) QrfColors.AccentPrimary else QrfColors.TextSecondary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationCard(
    summary: ConversationSummary,
    nowMs: Long,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onSnoozeClick: () -> Unit,
    onAlwaysLane: (Lane) -> Unit,
    onMakeVip: () -> Unit,
    onMuteApp: () -> Unit
) {
    var quickMenuExpanded by remember { mutableStateOf(false) }
    val conv = summary.conversation
    val isSnoozed = conv.snoozedUntil != null && conv.snoozedUntil > nowMs
    val showUrgentOverlay = !conv.laneOverridden && summary.hasUrgentMessage && conv.lane != Lane.URGENT
    val mediaTags = remember(summary.lastMessageText) {
        MediaPlaceholderDetector.detect(summary.lastMessageText)
    }
    val borderColor = when {
        conv.lane == Lane.URGENT || showUrgentOverlay -> QrfColors.AccentDanger.copy(alpha = 0.45f)
        conv.pinned -> QrfColors.AccentPrimary.copy(alpha = 0.5f)
        else -> QrfColors.Border
    }

    QrfCard(
        borderColor = borderColor,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SourceAccountBadge(badge = summary.sourceBadge)
            Text(
                text = conv.title,
                style = MaterialTheme.typography.titleMedium,
                color = QrfColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (conv.pinned) {
                Icon(
                    imageVector = QrfIcons.Pin,
                    contentDescription = "Pinned",
                    tint = QrfColors.AccentPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = formatTimestamp(conv.lastMessageAt, nowMs),
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
        }

        val preview = summary.lastMessageText
        if (!preview.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            val senderPrefix = summary.lastMessageSender
                ?.takeIf { it.isNotBlank() && it != conv.title }
                ?.let { "$it: " }
                .orEmpty()
            Text(
                text = "$senderPrefix$preview",
                style = MaterialTheme.typography.bodyMedium,
                color = if (summary.lastMessageDeleted) {
                    QrfColors.AccentDanger.copy(alpha = 0.9f)
                } else {
                    QrfColors.TextSecondary
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (conv.unreadCount > 0) {
                    StatusPill(
                        text = "${conv.unreadCount} unread",
                        textColor = QrfColors.Background,
                        backgroundColor = QrfColors.AccentPrimary
                    )
                }
                if (showUrgentOverlay) {
                    LaneBadge(lane = Lane.URGENT)
                } else if (conv.lane != Lane.DEFAULT) {
                    LaneBadge(lane = conv.lane)
                }
                if (summary.hasOtp) {
                    StatusPill(
                        text = "OTP",
                        textColor = QrfColors.AccentWarning,
                        backgroundColor = QrfColors.AccentWarningMuted
                    )
                }
                mediaTags.forEach { tag ->
                    StatusPill(
                        text = tag.label,
                        textColor = QrfColors.TextSecondary,
                        backgroundColor = QrfColors.SurfaceElevated,
                        borderColor = QrfColors.Border
                    )
                }
                if (summary.hasDeleted) {
                    StatusPill(
                        text = "Deleted",
                        textColor = QrfColors.AccentDanger,
                        backgroundColor = QrfColors.DangerSurface
                    )
                }
                if (isSnoozed) {
                    StatusPill(
                        text = "Snoozed",
                        textColor = QrfColors.AccentPrimary,
                        backgroundColor = QrfColors.SurfaceElevated
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onSnoozeClick,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = QrfIcons.Snooze,
                        contentDescription = "Snooze conversation",
                        tint = if (isSnoozed) QrfColors.AccentPrimary else QrfColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onTogglePin,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = QrfIcons.Pin,
                        contentDescription = if (conv.pinned) "Unpin conversation" else "Pin conversation",
                        tint = if (conv.pinned) QrfColors.AccentPrimary else QrfColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box {
                    IconButton(
                        onClick = { quickMenuExpanded = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = QrfIcons.MoreVert,
                            contentDescription = "Quick actions",
                            tint = QrfColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = quickMenuExpanded,
                        onDismissRequest = { quickMenuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Always Urgent") },
                            onClick = {
                                quickMenuExpanded = false
                                onAlwaysLane(Lane.URGENT)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Always Work") },
                            onClick = {
                                quickMenuExpanded = false
                                onAlwaysLane(Lane.WORK)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Always Noise") },
                            onClick = {
                                quickMenuExpanded = false
                                onAlwaysLane(Lane.NOISE)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Make VIP") },
                            onClick = {
                                quickMenuExpanded = false
                                onMakeVip()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Mute this app") },
                            onClick = {
                                quickMenuExpanded = false
                                onMuteApp()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SnoozePickerDialog(
    title: String,
    currentlySnoozed: Boolean,
    onDismiss: () -> Unit,
    onSelectSnoozeUntil: (Long?) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = {
            Text(
                text = "Snooze \"$title\"",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SnoozeOptionRow("15 minutes") {
                    onSelectSnoozeUntil(System.currentTimeMillis() + 15 * 60_000L)
                }
                SnoozeOptionRow("1 hour") {
                    onSelectSnoozeUntil(System.currentTimeMillis() + 60 * 60_000L)
                }
                SnoozeOptionRow("3 hours") {
                    onSelectSnoozeUntil(System.currentTimeMillis() + 3 * 60 * 60_000L)
                }
                SnoozeOptionRow("Tomorrow 9:00 AM") {
                    val cal = Calendar.getInstance().apply {
                        add(Calendar.DAY_OF_YEAR, 1)
                        set(Calendar.HOUR_OF_DAY, 9)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    onSelectSnoozeUntil(cal.timeInMillis)
                }
                if (currentlySnoozed) {
                    SnoozeOptionRow("Clear snooze", accent = true) {
                        onSelectSnoozeUntil(null)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = QrfColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun SnoozeOptionRow(
    label: String,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = QrfColors.SurfaceElevated,
        border = BorderStroke(1.dp, QrfColors.Border)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = if (accent) QrfColors.AccentPrimary else QrfColors.TextPrimary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        )
    }
}
