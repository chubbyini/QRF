package com.qrf.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qrf.app.capture.NotificationHealthMonitor
import com.qrf.app.data.db.SourceAccountEntity
import com.qrf.app.data.db.TriageRuleEntity
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.ui.RulesUiState
import com.qrf.app.ui.RulesViewModel
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.displayLabel
import com.qrf.app.ui.edge.LazyEdgePanelService
import com.qrf.app.ui.lock.canAuthenticateWithDevice
import com.qrf.app.ui.theme.QrfColors
import com.qrf.app.ui.widget.SojournerWidgetProvider

private enum class RulesDialog {
    CAPTURE,
    URGENT_RULES,
    WORK_RULES,
    NOISE_RULES,
    RETENTION,
    PIN_SETUP,
    ERASE_CONFIRM
}

@Composable
fun RulesScreen(
    viewModel: RulesViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsState()
    var activeDialog by remember { mutableStateOf<RulesDialog?>(null) }
    val isAndroid13Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var deviceAuthAvailable by remember(context) { mutableStateOf(canAuthenticateWithDevice(context)) }

    val roleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshHealth()
    }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val notificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
    }
    val overlayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(context)) {
            viewModel.setEdgePanelEnabled(true)
            LazyEdgePanelService.syncServiceState(context, enabled = true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Text(
                text = "Rules",
                style = MaterialTheme.typography.headlineMedium,
                color = QrfColors.TextPrimary
            )
            Text(
                text = "Plain-English controls · zero personal rules hardcoded",
                style = MaterialTheme.typography.bodyMedium,
                color = QrfColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Capture card
        item {
            RulesSummaryCard(
                title = "Capture",
                valueText = when (state.captureAppCount) {
                    0 -> "No apps yet"
                    1 -> "1 app on"
                    else -> "${state.captureAppCount} apps on"
                },
                subtitle = "${state.focusMode.displayLabel()} · Dismiss originals ${if (state.dismissOriginalsGlobal) "On" else "Off"}",
                onClick = { activeDialog = RulesDialog.CAPTURE }
            )
        }

        // Urgent lane card
        item {
            RulesSummaryCard(
                title = "Urgent lane",
                valueText = ruleCountLabel(state.urgentRuleCount),
                subtitle = "Priority messages that break through muted Focus Modes",
                accentColor = QrfColors.AccentDanger,
                onClick = { activeDialog = RulesDialog.URGENT_RULES }
            )
        }

        // Work lane card
        item {
            RulesSummaryCard(
                title = "Work lane",
                valueText = ruleCountLabel(state.workRuleCount),
                subtitle = "Route teams, clients, or work accounts into Work",
                accentColor = QrfColors.AccentPrimary,
                onClick = { activeDialog = RulesDialog.WORK_RULES }
            )
        }

        // Noise lane card
        item {
            val otherNoise = (state.noiseRuleCount - state.noiseAppCount).coerceAtLeast(0)
            val noiseValue = when {
                state.noiseAppCount == 1 && otherNoise == 0 -> "1 app"
                otherNoise == 0 -> "${state.noiseAppCount} apps"
                else -> "${state.noiseAppCount} apps · $otherNoise rules"
            }
            RulesSummaryCard(
                title = "Noise lane",
                valueText = noiseValue,
                subtitle = "Low-priority apps and keywords kept silent during focus",
                onClick = { activeDialog = RulesDialog.NOISE_RULES }
            )
        }

        // Keep history card
        item {
            RulesSummaryCard(
                title = "Keep history",
                valueText = "${state.retentionDays} days",
                subtitle = "Messages and call logs older than this are pruned daily",
                onClick = { activeDialog = RulesDialog.RETENTION }
            )
        }

        // Lock card
        item {
            QrfCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Lock",
                            style = MaterialTheme.typography.titleMedium,
                            color = QrfColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (state.appLockEnabled) {
                                "App Lock enabled · background capture stays live"
                            } else {
                                "Off · turn on to guard screens and redact lockscreen alerts"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = state.appLockEnabled,
                        onCheckedChange = { enabled ->
                            deviceAuthAvailable = canAuthenticateWithDevice(context)
                            viewModel.setAppLockEnabled(enabled)
                            SojournerWidgetProvider.refreshAll(context)
                        },
                        colors = qrfSwitchColors()
                    )
                }
                if (state.appLockEnabled && !deviceAuthAvailable && !state.pinConfigured) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = QrfColors.AccentWarningMuted,
                        border = BorderStroke(1.dp, QrfColors.AccentWarning.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "No device screen lock or fallback PIN is configured. Set a device lock or tap Set PIN below so QRF cannot be unlocked without verification.",
                            style = MaterialTheme.typography.labelMedium,
                            color = QrfColors.AccentWarning,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = QrfColors.Border)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Block screenshots (FLAG_SECURE)",
                            style = MaterialTheme.typography.titleSmall,
                            color = QrfColors.TextPrimary
                        )
                        Text(
                            text = "Hides QRF content from recents previews",
                            style = MaterialTheme.typography.labelMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Switch(
                        checked = state.flagSecureEnabled,
                        onCheckedChange = viewModel::setFlagSecureEnabled,
                        colors = qrfSwitchColors()
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = QrfColors.Border)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Fallback PIN",
                            style = MaterialTheme.typography.titleSmall,
                            color = QrfColors.TextPrimary
                        )
                        Text(
                            text = when {
                                state.isSavingPin -> "Saving PIN securely…"
                                state.pinConfigured -> "PIN configured (salted hash)"
                                else -> "Optional backup if biometric is unavailable"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (state.pinConfigured) {
                            TextButton(
                                onClick = viewModel::clearAppLockPin,
                                enabled = !state.isSavingPin
                            ) {
                                Text("Clear", color = QrfColors.TextSecondary, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        TextButton(
                            onClick = { activeDialog = RulesDialog.PIN_SETUP },
                            enabled = !state.isSavingPin
                        ) {
                            Text(
                                text = if (state.pinConfigured) "Change" else "Set PIN",
                                color = QrfColors.AccentPrimary,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
                if (isAndroid13Plus && !notificationsGranted) {
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = QrfColors.Border)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "QRF alerts permission",
                                style = MaterialTheme.typography.titleSmall,
                                color = QrfColors.TextPrimary
                            )
                            Text(
                                text = "Allow VIP Alerts, Snooze reminders, and Daily SITREP",
                                style = MaterialTheme.typography.labelMedium,
                                color = QrfColors.TextSecondary
                            )
                        }
                        TextButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        ) {
                            Text("Allow", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }

        // Edge Panel card
        item {
            QrfCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Edge Panel",
                            style = MaterialTheme.typography.titleMedium,
                            color = QrfColors.TextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (state.edgePanelEnabled) {
                                if (state.appLockEnabled) {
                                    "Active · blanks to Unlock screen while App Lock is ON"
                                } else {
                                    "Active · swipe handle for priority threads"
                                }
                            } else {
                                "Off · movable edge handle that inflates lazily on swipe"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = state.edgePanelEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !Settings.canDrawOverlays(context)) {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                runCatching { overlayLauncher.launch(intent) }
                            } else {
                                viewModel.setEdgePanelEnabled(enabled)
                                LazyEdgePanelService.syncServiceState(context, enabled = enabled)
                            }
                        },
                        colors = qrfSwitchColors()
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = QrfColors.Border)
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Handle side",
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.TextPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = !state.edgePanelOnRight,
                            onClick = { viewModel.setEdgePanelOnRight(false) },
                            label = { Text("Left") },
                            colors = qrfFilterChipColors()
                        )
                        FilterChip(
                            selected = state.edgePanelOnRight,
                            onClick = { viewModel.setEdgePanelOnRight(true) },
                            label = { Text("Right") },
                            colors = qrfFilterChipColors()
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Vertical position",
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.TextPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val presets = listOf("Top" to 0.2f, "Mid" to 0.45f, "Low" to 0.7f)
                        presets.forEach { (label, frac) ->
                            val selected = kotlin.math.abs(state.edgePanelVerticalFraction - frac) < 0.08f
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.setEdgePanelVerticalFraction(frac) },
                                label = { Text(label) },
                                colors = qrfFilterChipColors()
                            )
                        }
                    }
                }
            }
        }

        // Health check card
        item {
            HealthCheckCard(
                state = state,
                isAndroid13Plus = isAndroid13Plus,
                onRefresh = viewModel::refreshHealth,
                onOpenListenerSettings = {
                    runCatching {
                        context.startActivity(NotificationHealthMonitor.notificationListenerSettingsIntent())
                    }
                },
                onOpenAppInfo = {
                    runCatching {
                        context.startActivity(NotificationHealthMonitor.appDetailsSettingsIntent(context))
                    }
                },
                onRequestCallRole = {
                    val intent = NotificationHealthMonitor.requestCallScreeningRoleIntent(context)
                    if (intent != null) {
                        runCatching { roleLauncher.launch(intent) }
                    }
                },
                onOpenBatterySettings = {
                    runCatching {
                        context.startActivity(NotificationHealthMonitor.batteryOptimizationSettingsIntent())
                    }
                }
            )
        }

        // Erase all history card
        item {
            QrfCard(
                containerColor = QrfColors.DangerSurface,
                borderColor = QrfColors.AccentDanger.copy(alpha = 0.4f),
                onClick = { activeDialog = RulesDialog.ERASE_CONFIRM }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Erase all history",
                            style = MaterialTheme.typography.titleMedium,
                            color = QrfColors.AccentDanger
                        )
                        Text(
                            text = "Permanently deletes messages, conversations, and call logs",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Icon(
                        imageVector = QrfIcons.Deleted,
                        contentDescription = null,
                        tint = QrfColors.AccentDanger,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }

    when (activeDialog) {
        RulesDialog.CAPTURE -> CaptureAppsDialog(
            state = state,
            onDismiss = { activeDialog = null },
            onToggleGlobalDismiss = viewModel::setDismissOriginalsGlobal,
            onSelectFocusMode = viewModel::setFocusMode,
            onToggleCapture = viewModel::setSourceAccountCapture,
            onToggleAccountDismiss = viewModel::setSourceAccountDismissOriginal,
            onAddAccount = viewModel::addSourceAccount
        )
        RulesDialog.URGENT_RULES -> TriageRulesDialog(
            lane = Lane.URGENT,
            title = "Urgent lane rules",
            rules = state.triageRules.filter { it.lane == Lane.URGENT },
            sourceAccounts = state.sourceAccounts,
            onDismiss = { activeDialog = null },
            onSaveRule = { id, matchType, pattern, isVip ->
                viewModel.saveTriageRule(
                    id = id,
                    lane = Lane.URGENT,
                    matchType = matchType,
                    pattern = pattern,
                    isVip = isVip
                )
            },
            onToggleRule = viewModel::toggleTriageRule,
            onDeleteRule = viewModel::deleteTriageRule
        )
        RulesDialog.WORK_RULES -> TriageRulesDialog(
            lane = Lane.WORK,
            title = "Work lane rules",
            rules = state.triageRules.filter { it.lane == Lane.WORK },
            sourceAccounts = state.sourceAccounts,
            onDismiss = { activeDialog = null },
            onSaveRule = { id, matchType, pattern, isVip ->
                viewModel.saveTriageRule(
                    id = id,
                    lane = Lane.WORK,
                    matchType = matchType,
                    pattern = pattern,
                    isVip = isVip
                )
            },
            onToggleRule = viewModel::toggleTriageRule,
            onDeleteRule = viewModel::deleteTriageRule
        )
        RulesDialog.NOISE_RULES -> TriageRulesDialog(
            lane = Lane.NOISE,
            title = "Noise lane rules",
            rules = state.triageRules.filter { it.lane == Lane.NOISE },
            sourceAccounts = state.sourceAccounts,
            onDismiss = { activeDialog = null },
            onSaveRule = { id, matchType, pattern, isVip ->
                viewModel.saveTriageRule(
                    id = id,
                    lane = Lane.NOISE,
                    matchType = matchType,
                    pattern = pattern,
                    isVip = isVip
                )
            },
            onToggleRule = viewModel::toggleTriageRule,
            onDeleteRule = viewModel::deleteTriageRule
        )
        RulesDialog.RETENTION -> RetentionDialog(
            currentDays = state.retentionDays,
            onDismiss = { activeDialog = null },
            onSave = { days ->
                viewModel.setRetentionDays(days)
                activeDialog = null
            }
        )
        RulesDialog.PIN_SETUP -> PinSetupDialog(
            onDismiss = { activeDialog = null },
            onSave = { pin ->
                viewModel.setAppLockPin(pin)
                activeDialog = null
            }
        )
        RulesDialog.ERASE_CONFIRM -> AlertDialog(
            onDismissRequest = { activeDialog = null },
            containerColor = QrfColors.Surface,
            titleContentColor = QrfColors.TextPrimary,
            textContentColor = QrfColors.TextSecondary,
            title = { Text("Erase all history?") },
            text = {
                Text(
                    "This permanently deletes all saved messages, conversations, and call logs from the encrypted database. Your triage rules, source accounts, and allow/block lists remain intact."
                )
            },
            dismissButton = {
                TextButton(onClick = { activeDialog = null }) {
                    Text("Cancel", color = QrfColors.TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.eraseAllHistory()
                        activeDialog = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentDanger,
                        contentColor = QrfColors.Background
                    )
                ) {
                    Text("Erase")
                }
            }
        )
        null -> Unit
    }
}

@Composable
private fun RulesSummaryCard(
    title: String,
    valueText: String,
    subtitle: String,
    accentColor: androidx.compose.ui.graphics.Color = QrfColors.AccentPrimary,
    onClick: () -> Unit
) {
    QrfCard(onClick = onClick) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary
                    )
                    StatusPill(
                        text = valueText,
                        textColor = accentColor,
                        backgroundColor = QrfColors.SurfaceElevated
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
            Icon(
                imageVector = QrfIcons.ChevronRight,
                contentDescription = null,
                tint = QrfColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun HealthCheckCard(
    state: RulesUiState,
    isAndroid13Plus: Boolean,
    onRefresh: () -> Unit,
    onOpenListenerSettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onRequestCallRole: () -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    val health = state.healthStatus
    val overallHealthy = health.allHealthy
    val accent = if (overallHealthy) QrfColors.AccentHealthy else QrfColors.AccentWarning
    val badgeBg = if (overallHealthy) QrfColors.AccentHealthyMuted else QrfColors.AccentWarningMuted

    QrfCard(borderColor = accent.copy(alpha = 0.45f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = QrfIcons.Shield,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Health check",
                    style = MaterialTheme.typography.titleMedium,
                    color = QrfColors.TextPrimary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill(
                    text = if (overallHealthy) "Healthy" else "Action needed",
                    textColor = accent,
                    backgroundColor = badgeBg
                )
                TextButton(
                    onClick = onRefresh,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Refresh", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HealthRow(
            label = "Notification listener",
            ok = health.listenerConnected,
            okText = "Connected",
            badText = "Off",
            actionLabel = if (health.listenerConnected) "Manage" else "Enable",
            onAction = onOpenListenerSettings
        )
        Spacer(modifier = Modifier.height(8.dp))
        HealthRow(
            label = "Call screening role",
            ok = health.callScreeningHeld,
            okText = "Held",
            badText = "Not set",
            actionLabel = if (health.callScreeningHeld) "OK" else "Set role",
            onAction = onRequestCallRole
        )
        Spacer(modifier = Modifier.height(8.dp))
        HealthRow(
            label = "Battery optimization",
            ok = health.batteryExempt,
            okText = "Exempt",
            badText = "Restricted",
            actionLabel = if (health.batteryExempt) "Manage" else "Allow",
            onAction = onOpenBatterySettings
        )

        if (isAndroid13Plus && !health.listenerConnected) {
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = QrfColors.AccentWarningMuted,
                border = BorderStroke(1.dp, QrfColors.AccentWarning.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Android 13+ Restricted Settings guide",
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.AccentWarning
                    )
                    Text(
                        text = "1. Open App info below\n2. Tap the ⋮ menu in the top-right\n3. Choose \"Allow restricted settings\"\n4. Return and turn on Notification listener",
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextPrimary
                    )
                    OutlinedButton(
                        onClick = onOpenAppInfo,
                        border = BorderStroke(1.dp, QrfColors.AccentWarning.copy(alpha = 0.6f))
                    ) {
                        Text("Open App info", color = QrfColors.AccentWarning)
                    }
                }
            }
        } else if (!health.listenerConnected) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Sideloaded on Android 13+? Open App info → ⋮ → Allow restricted settings before enabling Notification listener.",
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
            TextButton(
                onClick = onOpenAppInfo,
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("Open App info", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun HealthRow(
    label: String,
    ok: Boolean,
    okText: String,
    badText: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    val color = if (ok) QrfColors.AccentHealthy else QrfColors.AccentWarning
    val bg = if (ok) QrfColors.AccentHealthyMuted else QrfColors.AccentWarningMuted
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = QrfColors.TextPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            StatusPill(text = if (ok) okText else badText, textColor = color, backgroundColor = bg)
        }
        TextButton(onClick = onAction) {
            Text(text = actionLabel, color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun CaptureAppsDialog(
    state: RulesUiState,
    onDismiss: () -> Unit,
    onToggleGlobalDismiss: (Boolean) -> Unit,
    onSelectFocusMode: (FocusMode) -> Unit,
    onToggleCapture: (SourceAccountEntity, Boolean, Boolean) -> Unit,
    onToggleAccountDismiss: (SourceAccountEntity, Boolean) -> Unit,
    onAddAccount: (String, Int, String, String) -> Unit
) {
    var packageInput by remember { mutableStateOf("") }
    var labelInput by remember { mutableStateOf("") }
    var badgeInput by remember { mutableStateOf("") }
    var profileInput by remember { mutableStateOf("0") }
    var wipeOnDisable by remember { mutableStateOf(false) }
    var pendingWipeAccount by remember { mutableStateOf<SourceAccountEntity?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Capture & Focus") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Focus Mode", style = MaterialTheme.typography.titleSmall, color = QrfColors.TextPrimary)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(FocusMode.entries) { mode ->
                        val selected = mode == state.focusMode
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectFocusMode(mode) },
                            label = { Text(mode.displayLabel().removePrefix("Focus: ")) },
                            colors = qrfFilterChipColors()
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Dismiss originals after saving",
                            style = MaterialTheme.typography.titleSmall,
                            color = QrfColors.TextPrimary
                        )
                        Text(
                            text = "Clears OS notification only after DB commit",
                            style = MaterialTheme.typography.labelMedium,
                            color = QrfColors.TextSecondary
                        )
                    }
                    Switch(
                        checked = state.dismissOriginalsGlobal,
                        onCheckedChange = onToggleGlobalDismiss,
                        colors = qrfSwitchColors()
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { wipeOnDisable = !wipeOnDisable }
                ) {
                    Checkbox(
                        checked = wipeOnDisable,
                        onCheckedChange = { wipeOnDisable = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = QrfColors.AccentDanger,
                            uncheckedColor = QrfColors.TextSecondary
                        )
                    )
                    Text(
                        text = "Wipe saved history when turning an app off",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.TextSecondary
                    )
                }

                HorizontalDivider(color = QrfColors.Border)
                Text("Source Accounts", style = MaterialTheme.typography.titleSmall, color = QrfColors.TextPrimary)

                if (state.sourceAccounts.isEmpty()) {
                    Text(
                        text = "No apps recorded yet. Accounts appear automatically when they notify, or add one below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                } else {
                    state.sourceAccounts.forEach { account ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = QrfColors.SurfaceElevated,
                            border = BorderStroke(1.dp, QrfColors.Border)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${account.label} (${account.badge})",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = QrfColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${account.packageName} · profile ${account.profileId}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = QrfColors.TextSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Switch(
                                        checked = account.captureEnabled,
                                        onCheckedChange = { enabled ->
                                            if (!enabled && wipeOnDisable) {
                                                pendingWipeAccount = account
                                            } else {
                                                onToggleCapture(account, enabled, false)
                                            }
                                        },
                                        colors = qrfSwitchColors()
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Dismiss originals for this source",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = QrfColors.TextSecondary
                                    )
                                    Switch(
                                        checked = account.dismissOriginal,
                                        onCheckedChange = { onToggleAccountDismiss(account, it) },
                                        colors = qrfSwitchColors()
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = QrfColors.Border)
                Text("Add source account", style = MaterialTheme.typography.titleSmall, color = QrfColors.TextPrimary)
                OutlinedTextField(
                    value = packageInput,
                    onValueChange = { packageInput = it },
                    label = { Text("Package name") },
                    placeholder = { Text("e.g. com.whatsapp") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = badgeInput,
                        onValueChange = { badgeInput = it },
                        label = { Text("Badge") },
                        placeholder = { Text("WA") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = qrfTextFieldColors()
                    )
                    OutlinedTextField(
                        value = profileInput,
                        onValueChange = { profileInput = it.filter(Char::isDigit) },
                        label = { Text("Profile ID") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(0.7f),
                        colors = qrfTextFieldColors()
                    )
                }
                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    label = { Text("Display label") },
                    placeholder = { Text("Optional") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )
                Button(
                    onClick = {
                        onAddAccount(
                            packageInput,
                            profileInput.toIntOrNull() ?: 0,
                            labelInput,
                            badgeInput
                        )
                        packageInput = ""
                        labelInput = ""
                        badgeInput = ""
                        profileInput = "0"
                    },
                    enabled = packageInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentPrimary,
                        contentColor = QrfColors.Background
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(imageVector = QrfIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add source")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = QrfColors.AccentPrimary)
            }
        }
    )

    val wipeTarget = pendingWipeAccount
    if (wipeTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingWipeAccount = null },
            containerColor = QrfColors.Surface,
            titleContentColor = QrfColors.TextPrimary,
            textContentColor = QrfColors.TextSecondary,
            title = { Text("Wipe ${wipeTarget.label} history?") },
            text = {
                Text(
                    "Turning off capture for ${wipeTarget.label} (${wipeTarget.badge}) with wipe enabled will permanently delete all saved messages and conversations for this source account."
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingWipeAccount = null }) {
                    Text("Cancel", color = QrfColors.TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onToggleCapture(wipeTarget, false, true)
                        pendingWipeAccount = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = QrfColors.AccentDanger,
                        contentColor = QrfColors.Background
                    )
                ) {
                    Text("Turn off & wipe")
                }
            }
        )
    }
}

@Composable
private fun TriageRulesDialog(
    lane: Lane,
    title: String,
    rules: List<TriageRuleEntity>,
    sourceAccounts: List<SourceAccountEntity>,
    onDismiss: () -> Unit,
    onSaveRule: (Long, MatchType, String, Boolean) -> Unit,
    onToggleRule: (TriageRuleEntity, Boolean) -> Unit,
    onDeleteRule: (Long) -> Unit
) {
    var editingId by remember { mutableStateOf(0L) }
    var matchType by remember {
        mutableStateOf(if (lane == Lane.NOISE) MatchType.APP_SOURCE else MatchType.KEYWORD)
    }
    var pattern by remember { mutableStateOf("") }
    var isVip by remember { mutableStateOf(lane == Lane.URGENT) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (rules.isEmpty()) {
                    Text(
                        text = "No rules configured for this lane yet. Add one below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                } else {
                    rules.forEach { rule ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = QrfColors.SurfaceElevated,
                            border = BorderStroke(1.dp, QrfColors.Border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    editingId = rule.id
                                    matchType = rule.matchType
                                    pattern = rule.pattern
                                    isVip = rule.isVip
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rule.pattern,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = QrfColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            append(matchTypeLabel(rule.matchType))
                                            if (rule.isVip) append(" · VIP Alert")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = QrfColors.TextSecondary
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { onToggleRule(rule, it) },
                                    colors = qrfSwitchColors()
                                )
                                IconButton(
                                    onClick = {
                                        if (editingId == rule.id) {
                                            editingId = 0L
                                            pattern = ""
                                            isVip = (lane == Lane.URGENT)
                                        }
                                        onDeleteRule(rule.id)
                                    },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = QrfIcons.Deleted,
                                        contentDescription = "Delete rule",
                                        tint = QrfColors.AccentDanger,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = QrfColors.Border)
                Text(
                    text = if (editingId == 0L) "Add rule" else "Edit rule",
                    style = MaterialTheme.typography.titleSmall,
                    color = QrfColors.TextPrimary
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(MatchType.entries) { type ->
                        val selected = matchType == type
                        FilterChip(
                            selected = selected,
                            onClick = { matchType = type },
                            label = { Text(matchTypeLabel(type), style = MaterialTheme.typography.labelMedium) },
                            colors = qrfFilterChipColors()
                        )
                    }
                }

                if (matchType == MatchType.APP_SOURCE && sourceAccounts.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(sourceAccounts, key = { it.id }) { account ->
                            val scopedPattern = "${account.packageName}:${account.profileId}"
                            FilterChip(
                                selected = pattern == scopedPattern,
                                onClick = { pattern = scopedPattern },
                                label = { Text(account.badge, style = MaterialTheme.typography.labelSmall) },
                                colors = qrfFilterChipColors()
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = {
                        Text(
                            when (matchType) {
                                MatchType.APP_SOURCE -> "Package or package:profile"
                                MatchType.SENDER_OR_TITLE -> "Sender or thread title"
                                MatchType.KEYWORD -> "Keyword or phrase"
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            when (matchType) {
                                MatchType.APP_SOURCE -> "e.g. com.whatsapp:0"
                                MatchType.SENDER_OR_TITLE -> "e.g. Deploy team"
                                MatchType.KEYWORD -> "e.g. outage"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )

                if (lane == Lane.URGENT || lane == Lane.WORK) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Trigger VIP Alert",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QrfColors.TextPrimary
                        )
                        Switch(
                            checked = isVip,
                            onCheckedChange = { isVip = it },
                            colors = qrfSwitchColors()
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (editingId != 0L) {
                        OutlinedButton(
                            onClick = {
                                editingId = 0L
                                pattern = ""
                                isVip = lane == Lane.URGENT
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel edit", color = QrfColors.TextSecondary)
                        }
                    }
                    Button(
                        onClick = {
                            onSaveRule(editingId, matchType, pattern, isVip)
                            editingId = 0L
                            pattern = ""
                            isVip = lane == Lane.URGENT
                        },
                        enabled = pattern.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = QrfColors.AccentPrimary,
                            contentColor = QrfColors.Background
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (editingId == 0L) "Add rule" else "Save")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done", color = QrfColors.AccentPrimary)
            }
        }
    )
}

@Composable
private fun RetentionDialog(
    currentDays: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit
) {
    var input by remember { mutableStateOf(currentDays.toString()) }
    val presets = listOf(7, 14, 30, 90, 365)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Keep history") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose how many days to keep saved messages and call logs.")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { days ->
                        val selected = input == days.toString()
                        FilterChip(
                            selected = selected,
                            onClick = { input = days.toString() },
                            label = { Text("${days}d") },
                            colors = qrfFilterChipColors()
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter(Char::isDigit) },
                    label = { Text("Days (minimum 1)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = QrfColors.TextSecondary)
            }
        },
        confirmButton = {
            val parsed = input.toIntOrNull()
            Button(
                onClick = { if (parsed != null && parsed >= 1) onSave(parsed) },
                enabled = parsed != null && parsed >= 1,
                colors = ButtonDefaults.buttonColors(
                    containerColor = QrfColors.AccentPrimary,
                    contentColor = QrfColors.Background
                )
            ) {
                Text("Save")
            }
        }
    )
}

private fun ruleCountLabel(count: Int): String = if (count == 1) "1 rule" else "$count rules"

@Composable
private fun PinSetupDialog(
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    val valid = pin.length >= 4 && pin == confirmPin

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Set App Lock PIN") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Enter a 4–12 digit fallback PIN. Only a salted hash is saved.")
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit).take(12) },
                    label = { Text("PIN") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )
                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { confirmPin = it.filter(Char::isDigit).take(12) },
                    label = { Text("Confirm PIN") },
                    singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                    colors = qrfTextFieldColors()
                )
                if (confirmPin.isNotEmpty() && pin != confirmPin) {
                    Text(
                        text = "PINs do not match",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.AccentDanger
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = QrfColors.TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(pin) },
                enabled = valid,
                colors = ButtonDefaults.buttonColors(
                    containerColor = QrfColors.AccentPrimary,
                    contentColor = QrfColors.Background
                )
            ) {
                Text("Save PIN")
            }
        }
    )
}

private fun matchTypeLabel(type: MatchType): String = when (type) {
    MatchType.APP_SOURCE -> "Source app"
    MatchType.SENDER_OR_TITLE -> "Sender/title"
    MatchType.KEYWORD -> "Keyword"
}

@Composable
private fun qrfSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = QrfColors.Background,
    checkedTrackColor = QrfColors.AccentPrimary,
    uncheckedThumbColor = QrfColors.TextSecondary,
    uncheckedTrackColor = QrfColors.SurfaceElevated,
    uncheckedBorderColor = QrfColors.Border
)

@Composable
private fun qrfFilterChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = QrfColors.SurfaceElevated,
    labelColor = QrfColors.TextSecondary,
    selectedContainerColor = QrfColors.AccentPrimaryMuted,
    selectedLabelColor = QrfColors.AccentPrimary
)

@Composable
private fun qrfTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = QrfColors.AccentPrimary,
    unfocusedBorderColor = QrfColors.Border,
    focusedTextColor = QrfColors.TextPrimary,
    unfocusedTextColor = QrfColors.TextPrimary,
    focusedContainerColor = QrfColors.Background,
    unfocusedContainerColor = QrfColors.Background,
    focusedLabelColor = QrfColors.AccentPrimary,
    unfocusedLabelColor = QrfColors.TextSecondary,
    cursorColor = QrfColors.AccentPrimary
)
