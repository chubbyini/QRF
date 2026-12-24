package com.qrf.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qrf.app.data.db.MessageWithThread
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.ui.components.EmptyStateCard
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.SourceAccountBadge
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.formatFullTimestamp
import com.qrf.app.ui.theme.QrfColors

@Composable
fun DeletedScreen(
    repository: MessageRepository,
    onOpenThread: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val deletedMessages by repository.observeDeletedMessages().collectAsState(initial = emptyList())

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
                    text = "Deleted",
                    style = MaterialTheme.typography.headlineMedium,
                    color = QrfColors.TextPrimary
                )
                Text(
                    text = "Original text preserved when senders retract messages",
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
            if (deletedMessages.isNotEmpty()) {
                StatusPill(
                    text = "${deletedMessages.size}",
                    textColor = QrfColors.AccentDanger,
                    backgroundColor = QrfColors.DangerSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (deletedMessages.isEmpty()) {
            EmptyStateCard(
                title = "No deleted messages caught",
                body = "Swiping away a notification never puts it here. Only messages retracted by the sender are flagged and preserved."
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(
                    items = deletedMessages,
                    key = { it.message.id }
                ) { entry ->
                    DeletedMessageCard(
                        entry = entry,
                        onClick = { onOpenThread(entry.message.conversationId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DeletedMessageCard(
    entry: MessageWithThread,
    onClick: () -> Unit
) {
    QrfCard(
        borderColor = QrfColors.AccentDanger.copy(alpha = 0.4f),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SourceAccountBadge(badge = entry.sourceBadge)
            Text(
                text = entry.threadTitle,
                style = MaterialTheme.typography.titleMedium,
                color = QrfColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StatusPill(
                text = "Deleted",
                textColor = QrfColors.AccentDanger,
                backgroundColor = QrfColors.DangerSurface
            )
        }

        if (entry.message.sender.isNotBlank() && entry.message.sender != entry.threadTitle) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.message.sender,
                style = MaterialTheme.typography.labelLarge,
                color = QrfColors.AccentPrimary
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        SelectionContainer {
            Text(
                text = entry.message.text,
                style = MaterialTheme.typography.bodyLarge,
                color = QrfColors.TextPrimary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Sent ${formatFullTimestamp(entry.message.sentAt)}",
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
            entry.message.deletedAt?.let { deletedAt ->
                Text(
                    text = "Deleted ${formatFullTimestamp(deletedAt)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = QrfColors.AccentDanger
                )
            }
        }
    }
}
