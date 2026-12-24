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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qrf.app.data.db.MessageWithThread
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.components.EmptyStateCard
import com.qrf.app.ui.components.LaneBadge
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.SourceAccountBadge
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.formatFullTimestamp
import com.qrf.app.ui.theme.QrfColors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest

private data class SearchCriteria(
    val query: String,
    val sourceAccountId: Long?,
    val lane: Lane?,
    val deletedOnly: Boolean
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@Composable
fun SearchScreen(
    repository: MessageRepository,
    onOpenThread: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val sourceAccounts by repository.observeSourceAccounts().collectAsState(initial = emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var selectedAccountId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedLane by rememberSaveable { mutableStateOf<Lane?>(null) }
    var deletedOnly by rememberSaveable { mutableStateOf(false) }

    val resultsFlow = remember(repository) {
        snapshotFlow {
            SearchCriteria(
                query = query,
                sourceAccountId = selectedAccountId,
                lane = selectedLane,
                deletedOnly = deletedOnly
            )
        }
            .distinctUntilChanged()
            .debounce { criteria -> if (criteria.query.isBlank()) 0L else 150L }
            .flatMapLatest { criteria ->
                repository.searchMessages(
                    query = criteria.query,
                    sourceAccountId = criteria.sourceAccountId,
                    lane = criteria.lane,
                    deletedOnly = criteria.deletedOnly
                )
            }
    }
    val results by resultsFlow.collectAsState(initial = emptyList())

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "Search",
            style = MaterialTheme.typography.headlineMedium,
            color = QrfColors.TextPrimary
        )
        Text(
            text = "Full-text encrypted on-device search",
            style = MaterialTheme.typography.bodyMedium,
            color = QrfColors.TextSecondary
        )

        Spacer(modifier = Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = {
                Text(
                    text = "Search sender or message text…",
                    color = QrfColors.TextSecondary
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = QrfIcons.Search,
                    contentDescription = null,
                    tint = QrfColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(
                            imageVector = QrfIcons.Close,
                            contentDescription = "Clear search",
                            tint = QrfColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = QrfColors.AccentPrimary,
                unfocusedBorderColor = QrfColors.Border,
                focusedContainerColor = QrfColors.Surface,
                unfocusedContainerColor = QrfColors.Surface,
                focusedTextColor = QrfColors.TextPrimary,
                unfocusedTextColor = QrfColors.TextPrimary,
                cursorColor = QrfColors.AccentPrimary
            )
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Lane + Deleted-only filter chips
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                FilterChip(
                    selected = deletedOnly,
                    onClick = { deletedOnly = !deletedOnly },
                    label = { Text("Deleted only", style = MaterialTheme.typography.labelLarge) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = QrfColors.Surface,
                        labelColor = QrfColors.TextSecondary,
                        selectedContainerColor = QrfColors.DangerSurface,
                        selectedLabelColor = QrfColors.AccentDanger
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = deletedOnly,
                        borderColor = QrfColors.Border,
                        selectedBorderColor = QrfColors.AccentDanger.copy(alpha = 0.6f)
                    )
                )
            }
            items(Lane.entries) { lane ->
                val selected = selectedLane == lane
                FilterChip(
                    selected = selected,
                    onClick = { selectedLane = if (selected) null else lane },
                    label = {
                        Text(
                            text = when (lane) {
                                Lane.URGENT -> "Urgent"
                                Lane.WORK -> "Work"
                                Lane.NOISE -> "Noise"
                                Lane.DEFAULT -> "General"
                            },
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

        // SourceAccount filter chips
        if (sourceAccounts.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    val allSelected = selectedAccountId == null
                    FilterChip(
                        selected = allSelected,
                        onClick = { selectedAccountId = null },
                        label = { Text("All sources", style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = QrfColors.Surface,
                            labelColor = QrfColors.TextSecondary,
                            selectedContainerColor = QrfColors.AccentPrimaryMuted,
                            selectedLabelColor = QrfColors.AccentPrimary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = allSelected,
                            borderColor = QrfColors.Border,
                            selectedBorderColor = QrfColors.AccentPrimary.copy(alpha = 0.6f)
                        )
                    )
                }
                items(sourceAccounts, key = { it.id }) { account ->
                    val selected = selectedAccountId == account.id
                    FilterChip(
                        selected = selected,
                        onClick = { selectedAccountId = if (selected) null else account.id },
                        label = { Text(account.badge, style = MaterialTheme.typography.labelMedium) },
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
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (results.isEmpty()) {
            EmptyStateCard(
                title = if (query.isBlank() && selectedAccountId == null && selectedLane == null && !deletedOnly) {
                    "Nothing saved yet"
                } else {
                    "No matching messages"
                },
                body = if (query.isBlank() && !deletedOnly && selectedLane == null && selectedAccountId == null) {
                    "Once notifications are captured, you can search across your entire offline history here."
                } else {
                    "Try a shorter keyword or clear one of the active filters."
                }
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                items(items = results, key = { it.message.id }) { entry ->
                    SearchResultCard(
                        entry = entry,
                        onClick = { onOpenThread(entry.message.conversationId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    entry: MessageWithThread,
    onClick: () -> Unit
) {
    val isDeleted = entry.message.deletedAt != null
    QrfCard(
        borderColor = if (isDeleted) QrfColors.AccentDanger.copy(alpha = 0.4f) else QrfColors.Border,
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
                style = MaterialTheme.typography.titleSmall,
                color = QrfColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = formatFullTimestamp(entry.message.sentAt),
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        val prefix = entry.message.sender
            .takeIf { it.isNotBlank() && it != entry.threadTitle }
            ?.let { "$it: " }
            .orEmpty()
        Text(
            text = "$prefix${entry.message.text}",
            style = MaterialTheme.typography.bodyLarge,
            color = QrfColors.TextPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (entry.message.messageLane != Lane.DEFAULT) {
                LaneBadge(lane = entry.message.messageLane)
            } else if (entry.conversationLane != Lane.DEFAULT) {
                LaneBadge(lane = entry.conversationLane)
            }
            if (isDeleted) {
                StatusPill(
                    text = "Deleted",
                    textColor = QrfColors.AccentDanger,
                    backgroundColor = QrfColors.DangerSurface
                )
            }
            if (!entry.message.detectedOtp.isNullOrBlank()) {
                StatusPill(
                    text = "OTP",
                    textColor = QrfColors.AccentWarning,
                    backgroundColor = QrfColors.AccentWarningMuted
                )
            }
        }
    }
}
