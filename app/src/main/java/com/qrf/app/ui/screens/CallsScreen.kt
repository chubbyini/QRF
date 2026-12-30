package com.qrf.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.qrf.app.capture.HealthStatus
import com.qrf.app.capture.NotificationHealthMonitor
import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.domain.calls.CountryCodeResolver
import com.qrf.app.domain.calls.PhoneNormalizer
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import com.qrf.app.ui.AddCallEntryResult
import com.qrf.app.ui.AutoSmsUpdateResult
import com.qrf.app.ui.CallsUiState
import com.qrf.app.ui.CallsViewModel
import com.qrf.app.ui.components.EmptyStateCard
import com.qrf.app.ui.components.QrfCard
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.StatusPill
import com.qrf.app.ui.components.formatFullTimestamp
import com.qrf.app.ui.theme.QrfColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PickedContactNumbers(
    val displayName: String,
    val numbers: List<String>
)

private data class EntryFeedback(
    val message: String,
    val isWarning: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallsScreen(
    viewModel: CallsViewModel,
    modifier: Modifier = Modifier,
    healthStatus: HealthStatus? = null,
    onRefreshHealth: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiScope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsState()

    var hasReadContacts by remember {
        mutableStateOf(hasPermission(context, Manifest.permission.READ_CONTACTS))
    }
    var hasSendSms by remember {
        mutableStateOf(hasPermission(context, Manifest.permission.SEND_SMS))
    }
    var hasDndAccess by remember {
        mutableStateOf(NotificationHealthMonitor.isDndAccessGranted(context))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasReadContacts = hasPermission(context, Manifest.permission.READ_CONTACTS)
                hasSendSms = hasPermission(context, Manifest.permission.SEND_SMS)
                hasDndAccess = NotificationHealthMonitor.isDndAccessGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var selectedListType by rememberSaveable { mutableStateOf(CallListType.ALLOW) }
    var numberInput by rememberSaveable { mutableStateOf("") }
    var nameInput by rememberSaveable { mutableStateOf("") }
    var blockRejectInsteadOfSilence by rememberSaveable { mutableStateOf(false) }
    var entryFeedback by remember { mutableStateOf<EntryFeedback?>(null) }
    var autoSmsFeedback by remember { mutableStateOf<String?>(null) }
    var pendingPickAfterGrant by remember { mutableStateOf(false) }
    var multiNumberContact by remember { mutableStateOf<PickedContactNumbers?>(null) }
    var showRepeatDialog by remember { mutableStateOf(false) }
    var showAutoSmsDialog by remember { mutableStateOf(false) }
    var showCountryCodeDialog by remember { mutableStateOf(false) }

    val handleAddResult: (AddCallEntryResult, Boolean) -> Unit = { result, clearManualInputs ->
        when (result) {
            is AddCallEntryResult.Added -> {
                if (clearManualInputs) {
                    numberInput = ""
                    nameInput = ""
                }
                entryFeedback = if (result.blockPrecedenceWarning) {
                    EntryFeedback(
                        message = "Added ${result.normalizedNumber} to Allow list, but it is also in the Block list (Block takes precedence).",
                        isWarning = true
                    )
                } else {
                    null
                }
            }
            is AddCallEntryResult.Duplicate -> {
                val listLabel = if (result.listType == CallListType.ALLOW) "Allow" else "Block"
                entryFeedback = EntryFeedback(
                    message = "${result.normalizedNumber} is already in the $listLabel list.",
                    isWarning = true
                )
            }
            AddCallEntryResult.InvalidNumber -> {
                entryFeedback = EntryFeedback(
                    message = "Enter a valid phone number (shortcodes and private numbers cannot be listed)."
                )
            }
        }
    }

    val pickContactLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickContact()
    ) { contactUri ->
        if (contactUri == null) return@rememberLauncherForActivityResult
        uiScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                resolveContactNumbers(context, contactUri, state.effectiveCountryCode)
            }
            if (resolved == null || resolved.numbers.isEmpty()) {
                entryFeedback = EntryFeedback("Selected contact has no valid phone number.")
                return@launch
            }
            if (resolved.numbers.size == 1) {
                viewModel.addCallEntry(
                    rawNumber = resolved.numbers.first(),
                    displayName = resolved.displayName,
                    listType = selectedListType,
                    rejectInsteadOfSilence = selectedListType == CallListType.BLOCK && blockRejectInsteadOfSilence
                ) { result ->
                    handleAddResult(result, false)
                }
            } else {
                multiNumberContact = resolved
            }
        }
    }

    val readContactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasReadContacts = granted || hasPermission(context, Manifest.permission.READ_CONTACTS)
        val shouldPick = pendingPickAfterGrant
        pendingPickAfterGrant = false
        if (granted && shouldPick) {
            pickContactLauncher.launch(null)
        } else if (!granted && shouldPick) {
            entryFeedback = EntryFeedback("Contacts permission is needed to pick a contact.")
        }
    }

    val sendSmsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasSendSms = granted || hasPermission(context, Manifest.permission.SEND_SMS)
    }

    val callRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onRefreshHealth()
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (healthStatus != null && !healthStatus.callScreeningHeld) {
            item {
                QrfCard(
                    containerColor = QrfColors.AccentWarningMuted,
                    borderColor = QrfColors.AccentWarning.copy(alpha = 0.5f)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Call screening is not active",
                            style = MaterialTheme.typography.titleSmall,
                            color = QrfColors.AccentWarning
                        )
                        Text(
                            text = "Set QRF as your Call Screening app so unknown, allowlisted, and blocked callers can be screened automatically.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = QrfColors.TextPrimary
                        )
                        Button(
                            onClick = {
                                val intent = NotificationHealthMonitor.requestCallScreeningRoleIntent(context)
                                    ?: NotificationHealthMonitor.appDetailsSettingsIntent(context)
                                runCatching { callRoleLauncher.launch(intent) }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = QrfColors.AccentPrimary,
                                contentColor = QrfColors.Background
                            )
                        ) {
                            Text("Set QRF as Call Screening App")
                        }
                    }
                }
            }
        }

        item {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(modifier = Modifier.align(Alignment.CenterVertically)) {
                    Text(
                        text = "Calls",
                        style = MaterialTheme.typography.headlineMedium,
                        color = QrfColors.TextPrimary
                    )
                    Text(
                        text = "On-device call screening · offline",
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                }
                StatusPill(
                    text = state.callMode.shortLabel(),
                    textColor = QrfColors.AccentPrimary,
                    backgroundColor = QrfColors.AccentPrimaryMuted,
                    borderColor = QrfColors.AccentPrimary.copy(alpha = 0.25f),
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Screening mode & global toggles
        item {
            ScreeningModeCard(
                state = state,
                hasReadContacts = hasReadContacts,
                onSelectMode = viewModel::setCallMode,
                onToggleSavedContacts = { enabled ->
                    viewModel.setAllowAllSavedContacts(enabled)
                    if (enabled && !hasReadContacts) {
                        pendingPickAfterGrant = false
                        readContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                },
                onRequestContactsPermission = {
                    pendingPickAfterGrant = false
                    readContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                },
                onToggleRejectDefault = viewModel::setDefaultRejectInsteadOfSilence
            )
        }

        // WhatsApp call screening (WA, WA Dual, WA Biz)
        item {
            WhatsAppCallScreeningCard(
                enabled = state.whatsappCallScreeningEnabled,
                declineByDefault = state.whatsappCallDeclineByDefault,
                autoReplyEnabled = state.whatsappCallAutoReplyEnabled,
                cooldownMinutes = state.autoSmsConfig.cooldownMinutes,
                hasDndAccess = hasDndAccess,
                onToggleEnabled = viewModel::setWhatsappCallScreeningEnabled,
                onToggleDeclineByDefault = viewModel::setWhatsappCallDeclineByDefault,
                onToggleAutoReply = viewModel::setWhatsAppCallAutoReplyEnabled,
                onOpenDndSettings = {
                    runCatching {
                        context.startActivity(NotificationHealthMonitor.dndAccessSettingsIntent())
                    }
                }
            )
        }

        // Default country code (auto SIM/network or manual override)
        item {
            CountryCodeCard(
                configuredOverride = state.configuredCountryCode,
                effectiveCountryCode = state.effectiveCountryCode,
                onEdit = { showCountryCodeDialog = true },
                onClearOverride = { viewModel.setDefaultCountryCode("") }
            )
        }

        // Allow / Block list editor
        item {
            AllowBlockListCard(
                selectedListType = selectedListType,
                allowEntries = state.allowEntries,
                blockEntries = state.blockEntries,
                numberInput = numberInput,
                nameInput = nameInput,
                blockRejectInsteadOfSilence = blockRejectInsteadOfSilence,
                feedback = entryFeedback,
                onSelectListType = {
                    selectedListType = it
                    entryFeedback = null
                },
                onNumberChange = {
                    numberInput = it
                    entryFeedback = null
                },
                onNameChange = { nameInput = it },
                onToggleBlockReject = { blockRejectInsteadOfSilence = it },
                onAddManual = {
                    viewModel.addCallEntry(
                        rawNumber = numberInput,
                        displayName = nameInput,
                        listType = selectedListType,
                        rejectInsteadOfSilence = selectedListType == CallListType.BLOCK && blockRejectInsteadOfSilence
                    ) { result ->
                        handleAddResult(result, true)
                    }
                },
                onPickContact = {
                    entryFeedback = null
                    if (hasReadContacts) {
                        pickContactLauncher.launch(null)
                    } else {
                        pendingPickAfterGrant = true
                        readContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                },
                onRemoveEntry = viewModel::removeCallEntry
            )
        }

        // Repeat-caller breakthrough
        item {
            RepeatCallerCard(
                config = state.repeatConfig,
                onToggleEnabled = { enabled ->
                    viewModel.updateRepeatConfig(
                        enabled = enabled,
                        thresholdCalls = state.repeatConfig.thresholdCalls,
                        windowMinutes = state.repeatConfig.windowMinutes
                    )
                },
                onConfigure = { showRepeatDialog = true }
            )
        }

        // Auto-SMS config
        item {
            AutoSmsCard(
                config = state.autoSmsConfig,
                hasSendSms = hasSendSms,
                feedback = autoSmsFeedback,
                onToggleEnabled = { enabled ->
                    when (
                        viewModel.updateAutoSmsConfig(
                            enabled = enabled,
                            template = state.autoSmsConfig.template,
                            cooldownMinutes = state.autoSmsConfig.cooldownMinutes
                        )
                    ) {
                        AutoSmsUpdateResult.Saved -> {
                            autoSmsFeedback = null
                            if (enabled && !hasSendSms) {
                                sendSmsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                            }
                        }
                        AutoSmsUpdateResult.BlankTemplateWhenEnabled -> {
                            autoSmsFeedback = "Enter an Auto-SMS message before enabling."
                            showAutoSmsDialog = true
                        }
                        AutoSmsUpdateResult.InvalidCooldown -> {
                            autoSmsFeedback = "Cooldown minutes must be 0 or greater."
                        }
                    }
                },
                onRequestSmsPermission = {
                    sendSmsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
                },
                onConfigure = {
                    autoSmsFeedback = null
                    showAutoSmsDialog = true
                }
            )
        }

        // Screened call log header
        item {
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Screened calls",
                    style = MaterialTheme.typography.titleLarge,
                    color = QrfColors.TextPrimary,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                StatusPill(
                    text = "${state.callLog.size}",
                    textColor = QrfColors.TextSecondary,
                    backgroundColor = QrfColors.SurfaceElevated,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            }
        }

        if (state.callLog.isEmpty()) {
            item {
                EmptyStateCard(
                    title = "No screened calls yet",
                    body = "Incoming calls screened by QRF appear here chronologically with active mode, decision, and Auto-SMS status."
                )
            }
        } else {
            items(
                items = state.callLog,
                key = { it.id }
            ) { entry ->
                ScreenedCallLogCard(
                    entry = entry,
                    replyTemplate = state.autoSmsConfig.template
                )
            }
        }
    }

    val pickedMultiple = multiNumberContact
    if (pickedMultiple != null) {
        PickPhoneNumberDialog(
            contact = pickedMultiple,
            listType = selectedListType,
            onDismiss = { multiNumberContact = null },
            onSelectNumber = { chosen ->
                viewModel.addCallEntry(
                    rawNumber = chosen,
                    displayName = pickedMultiple.displayName,
                    listType = selectedListType,
                    rejectInsteadOfSilence = selectedListType == CallListType.BLOCK && blockRejectInsteadOfSilence
                ) { result ->
                    handleAddResult(result, false)
                }
                multiNumberContact = null
            }
        )
    }

    if (showRepeatDialog) {
        RepeatCallerConfigDialog(
            current = state.repeatConfig,
            onDismiss = { showRepeatDialog = false },
            onSave = { threshold, windowMinutes ->
                viewModel.updateRepeatConfig(
                    enabled = state.repeatConfig.enabled,
                    thresholdCalls = threshold,
                    windowMinutes = windowMinutes
                )
                showRepeatDialog = false
            }
        )
    }

    if (showAutoSmsDialog) {
        AutoSmsConfigDialog(
            current = state.autoSmsConfig,
            onDismiss = { showAutoSmsDialog = false },
            onSave = { template, cooldownMinutes ->
                when (
                    viewModel.updateAutoSmsConfig(
                        enabled = state.autoSmsConfig.enabled,
                        template = template,
                        cooldownMinutes = cooldownMinutes
                    )
                ) {
                    AutoSmsUpdateResult.Saved -> {
                        autoSmsFeedback = null
                        showAutoSmsDialog = false
                    }
                    AutoSmsUpdateResult.BlankTemplateWhenEnabled -> {
                        autoSmsFeedback = "Enter an Auto-SMS message before enabling."
                    }
                    AutoSmsUpdateResult.InvalidCooldown -> {
                        autoSmsFeedback = "Cooldown minutes must be 0 or greater."
                    }
                }
            }
        )
    }

    if (showCountryCodeDialog) {
        CountryCodeDialog(
            currentOverride = state.configuredCountryCode,
            effectiveCountryCode = state.effectiveCountryCode,
            onDismiss = { showCountryCodeDialog = false },
            onSave = { raw ->
                if (viewModel.setDefaultCountryCode(raw)) {
                    showCountryCodeDialog = false
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScreeningModeCard(
    state: CallsUiState,
    hasReadContacts: Boolean,
    onSelectMode: (CallMode) -> Unit,
    onToggleSavedContacts: (Boolean) -> Unit,
    onRequestContactsPermission: () -> Unit,
    onToggleRejectDefault: (Boolean) -> Unit
) {
    QrfCard {
        Text(
            text = "Screening mode",
            style = MaterialTheme.typography.titleMedium,
            color = QrfColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = state.callMode.description(),
            style = MaterialTheme.typography.bodyMedium,
            color = QrfColors.TextSecondary
        )
        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CallMode.entries.forEach { mode ->
                val selected = state.callMode == mode
                FilterChip(
                    selected = selected,
                    onClick = { onSelectMode(mode) },
                    label = { Text(mode.shortLabel(), style = MaterialTheme.typography.labelLarge) },
                    colors = callFilterChipColors(),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selected,
                        borderColor = QrfColors.Border,
                        selectedBorderColor = QrfColors.AccentPrimary.copy(alpha = 0.6f)
                    )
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
                    text = "Allow all saved contacts",
                    style = MaterialTheme.typography.titleSmall,
                    color = QrfColors.TextPrimary
                )
                Text(
                    text = "Contacts ring in Allow-list mode unless explicitly blocked",
                    style = MaterialTheme.typography.labelMedium,
                    color = QrfColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = state.allowAllSavedContacts,
                onCheckedChange = onToggleSavedContacts,
                colors = callSwitchColors()
            )
        }

        if (state.allowAllSavedContacts && !hasReadContacts) {
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusPill(
                    text = "Contacts permission needed",
                    textColor = QrfColors.AccentWarning,
                    backgroundColor = QrfColors.AccentWarningMuted,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                TextButton(
                    onClick = onRequestContactsPermission,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.align(Alignment.CenterVertically)
                ) {
                    Text("Grant", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
                }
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
                    text = "Reject instead of silence",
                    style = MaterialTheme.typography.titleSmall,
                    color = QrfColors.TextPrimary
                )
                Text(
                    text = "Decline screened calls instead of silently muting ringtone",
                    style = MaterialTheme.typography.labelMedium,
                    color = QrfColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = state.defaultRejectInsteadOfSilence,
                onCheckedChange = onToggleRejectDefault,
                colors = callSwitchColors()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AllowBlockListCard(
    selectedListType: CallListType,
    allowEntries: List<CallEntryEntity>,
    blockEntries: List<CallEntryEntity>,
    numberInput: String,
    nameInput: String,
    blockRejectInsteadOfSilence: Boolean,
    feedback: EntryFeedback?,
    onSelectListType: (CallListType) -> Unit,
    onNumberChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onToggleBlockReject: (Boolean) -> Unit,
    onAddManual: () -> Unit,
    onPickContact: () -> Unit,
    onRemoveEntry: (Long) -> Unit
) {
    val activeEntries = if (selectedListType == CallListType.ALLOW) allowEntries else blockEntries

    QrfCard {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Allow & Block lists",
                style = MaterialTheme.typography.titleMedium,
                color = QrfColors.TextPrimary,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
            StatusPill(
                text = "${allowEntries.size} allow · ${blockEntries.size} block",
                textColor = QrfColors.TextSecondary,
                backgroundColor = QrfColors.SurfaceElevated,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedListType == CallListType.ALLOW,
                onClick = { onSelectListType(CallListType.ALLOW) },
                label = { Text("Allow (${allowEntries.size})") },
                colors = callFilterChipColors()
            )
            FilterChip(
                selected = selectedListType == CallListType.BLOCK,
                onClick = { onSelectListType(CallListType.BLOCK) },
                label = { Text("Block (${blockEntries.size})") },
                colors = callFilterChipColors()
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        OutlinedTextField(
            value = numberInput,
            onValueChange = onNumberChange,
            label = { Text("Phone number") },
            placeholder = { Text("+2348012345678 or 0801...") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth(),
            colors = callTextFieldColors()
        )
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = nameInput,
            onValueChange = onNameChange,
            label = { Text("Label / name (optional)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            colors = callTextFieldColors()
        )

        if (selectedListType == CallListType.BLOCK) {
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleBlockReject(!blockRejectInsteadOfSilence) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = blockRejectInsteadOfSilence,
                    onCheckedChange = onToggleBlockReject,
                    colors = CheckboxDefaults.colors(
                        checkedColor = QrfColors.AccentDanger,
                        uncheckedColor = QrfColors.TextSecondary,
                        checkmarkColor = QrfColors.Background
                    )
                )
                Text(
                    text = "Reject call immediately for this blocked number",
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextPrimary
                )
            }
        }

        if (feedback != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = feedback.message,
                style = MaterialTheme.typography.labelMedium,
                color = if (feedback.isWarning) QrfColors.AccentWarning else QrfColors.AccentDanger
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onAddManual,
                enabled = numberInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = QrfColors.AccentPrimary,
                    contentColor = QrfColors.Background
                ),
                modifier = Modifier.weight(1f)
            ) {
                Text(if (selectedListType == CallListType.ALLOW) "Add to Allow" else "Add to Block")
            }
            OutlinedButton(
                onClick = onPickContact,
                border = BorderStroke(1.dp, QrfColors.Border),
                modifier = Modifier.weight(1f)
            ) {
                Text("Pick contact", color = QrfColors.AccentPrimary)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(color = QrfColors.Border)
        Spacer(modifier = Modifier.height(10.dp))

        if (activeEntries.isEmpty()) {
            Text(
                text = if (selectedListType == CallListType.ALLOW) {
                    "No allow-listed numbers yet."
                } else {
                    "No blocked numbers yet."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = QrfColors.TextSecondary
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                activeEntries.forEach { entry ->
                    CallEntryRow(
                        entry = entry,
                        onRemove = { onRemoveEntry(entry.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CallEntryRow(
    entry: CallEntryEntity,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = QrfColors.SurfaceElevated,
        border = BorderStroke(1.dp, QrfColors.Border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = entry.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (entry.listType == CallListType.BLOCK && entry.rejectInsteadOfSilence) {
                        StatusPill(
                            text = "Reject",
                            textColor = QrfColors.AccentDanger,
                            backgroundColor = QrfColors.DangerSurface
                        )
                    }
                }
                if (entry.displayName != entry.normalizedNumber) {
                    Text(
                        text = entry.normalizedNumber,
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                }
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = QrfIcons.Close,
                    contentDescription = "Remove ${entry.displayName}",
                    tint = QrfColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatCallerCard(
    config: RepeatCallerConfig,
    onToggleEnabled: (Boolean) -> Unit,
    onConfigure: () -> Unit
) {
    QrfCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Repeat-caller breakthrough",
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    StatusPill(
                        text = "${config.thresholdCalls} in ${config.windowMinutes}m",
                        textColor = if (config.enabled) QrfColors.AccentHealthy else QrfColors.TextSecondary,
                        backgroundColor = if (config.enabled) QrfColors.AccentHealthyMuted else QrfColors.SurfaceElevated,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (config.enabled) {
                        "Allows ${config.thresholdCalls} calls within ${config.windowMinutes} minutes from non-blocked numbers"
                    } else {
                        "Off · repeated callers stay silenced"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = config.enabled,
                onCheckedChange = onToggleEnabled,
                colors = callSwitchColors()
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        TextButton(
            onClick = onConfigure,
            contentPadding = PaddingValues(0.dp)
        ) {
            Text(
                text = "Configure threshold & window",
                color = QrfColors.AccentPrimary,
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoSmsCard(
    config: AutoSmsConfig,
    hasSendSms: Boolean,
    feedback: String?,
    onToggleEnabled: (Boolean) -> Unit,
    onRequestSmsPermission: () -> Unit,
    onConfigure: () -> Unit
) {
    QrfCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Auto-SMS",
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    StatusPill(
                        text = "${config.cooldownMinutes}m cooldown",
                        textColor = if (config.enabled) QrfColors.AccentPrimary else QrfColors.TextSecondary,
                        backgroundColor = if (config.enabled) QrfColors.AccentPrimaryMuted else QrfColors.SurfaceElevated,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = config.template.ifBlank { "No Auto-SMS template configured" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = config.enabled,
                onCheckedChange = onToggleEnabled,
                colors = callSwitchColors()
            )
        }

        if (feedback != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = feedback,
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.AccentDanger
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StatusPill(
                text = if (hasSendSms) "SEND_SMS granted" else "SEND_SMS permission required",
                textColor = if (hasSendSms) QrfColors.AccentHealthy else QrfColors.AccentWarning,
                backgroundColor = if (hasSendSms) QrfColors.AccentHealthyMuted else QrfColors.AccentWarningMuted,
                modifier = Modifier.align(Alignment.CenterVertically)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.align(Alignment.CenterVertically)
            ) {
                if (!hasSendSms) {
                    TextButton(
                        onClick = onRequestSmsPermission,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Grant", color = QrfColors.AccentWarning, style = MaterialTheme.typography.labelLarge)
                    }
                }
                TextButton(
                    onClick = onConfigure,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text("Edit", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhatsAppCallScreeningCard(
    enabled: Boolean,
    declineByDefault: Boolean,
    autoReplyEnabled: Boolean,
    cooldownMinutes: Int,
    hasDndAccess: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleDeclineByDefault: (Boolean) -> Unit,
    onToggleAutoReply: (Boolean) -> Unit,
    onOpenDndSettings: () -> Unit
) {
    QrfCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "WhatsApp call screening",
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    StatusPill(
                        text = "WA · Dual · Biz",
                        textColor = if (enabled) QrfColors.AccentPrimary else QrfColors.TextSecondary,
                        backgroundColor = if (enabled) QrfColors.AccentPrimaryMuted else QrfColors.SurfaceElevated,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Screens incoming WhatsApp calls using your Call Mode, Allow/Block lists (name or number), saved contacts, and Repeat-Caller Breakthrough.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                colors = callSwitchColors()
            )
        }

        if (enabled) {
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
                        text = "Decline instead of silence",
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.TextPrimary
                    )
                    Text(
                        text = "Triggers WhatsApp's Decline button instead of temporary DND mute",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = declineByDefault,
                    onCheckedChange = onToggleDeclineByDefault,
                    colors = callSwitchColors()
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
                        text = "Auto-reply on WhatsApp",
                        style = MaterialTheme.typography.titleSmall,
                        color = QrfColors.TextPrimary
                    )
                    Text(
                        text = "Replies with your Auto-SMS template when a recent chat notification is available (${cooldownMinutes}m cooldown)",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.TextSecondary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = autoReplyEnabled,
                    onCheckedChange = onToggleAutoReply,
                    colors = callSwitchColors()
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StatusPill(
                    text = if (hasDndAccess) "DND access granted" else "DND access recommended for Silence",
                    textColor = if (hasDndAccess) QrfColors.AccentHealthy else QrfColors.AccentWarning,
                    backgroundColor = if (hasDndAccess) QrfColors.AccentHealthyMuted else QrfColors.AccentWarningMuted,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
                if (!hasDndAccess) {
                    TextButton(
                        onClick = onOpenDndSettings,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.align(Alignment.CenterVertically)
                    ) {
                        Text("Grant", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScreenedCallLogCard(
    entry: CallLogEntity,
    replyTemplate: String
) {
    val context = LocalContext.current
    val isWhatsApp = entry.normalizedNumber?.startsWith("wa:") == true
    val waBadge = if (isWhatsApp) entry.rawNumber?.takeIf { it.isNotBlank() } else null
    val waPhone = if (isWhatsApp) {
        entry.normalizedNumber?.substringAfter(':', "")?.substringAfter(':', "")
            ?.takeIf { it.startsWith("+") }
    } else {
        null
    }
    val primaryLabel = entry.contactName?.takeIf { it.isNotBlank() }
        ?: waPhone
        ?: entry.normalizedNumber
        ?: entry.rawNumber
        ?: "Private / Unknown"
    val secondaryNumber = when {
        isWhatsApp -> waPhone?.takeIf { it != entry.contactName }
        !entry.contactName.isNullOrBlank() -> entry.normalizedNumber ?: entry.rawNumber
        else -> null
    }
    val (decisionLabel, decisionFg, decisionBg) = entry.decision.badgeStyle()

    QrfCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = primaryLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = QrfColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!secondaryNumber.isNullOrBlank()) {
                    Text(
                        text = secondaryNumber,
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = formatFullTimestamp(entry.calledAt),
                style = MaterialTheme.typography.labelMedium,
                color = QrfColors.TextSecondary
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (waBadge != null) {
                StatusPill(
                    text = waBadge,
                    textColor = QrfColors.AccentPrimary,
                    backgroundColor = QrfColors.AccentPrimaryMuted,
                    borderColor = QrfColors.AccentPrimary.copy(alpha = 0.25f)
                )
            }
            StatusPill(
                text = entry.callMode.shortLabel(),
                textColor = QrfColors.TextSecondary,
                backgroundColor = QrfColors.SurfaceElevated
            )
            StatusPill(
                text = decisionLabel,
                textColor = decisionFg,
                backgroundColor = decisionBg
            )
            if (entry.autoSmsSent) {
                StatusPill(
                    text = if (isWhatsApp) "WA reply sent" else "Auto-SMS",
                    textColor = QrfColors.AccentPrimary,
                    backgroundColor = QrfColors.AccentPrimaryMuted,
                    borderColor = QrfColors.AccentPrimary.copy(alpha = 0.25f)
                )
            }
            val digits = waPhone?.filter { it.isDigit() }.orEmpty()
            if (isWhatsApp && digits.isNotEmpty()) {
                OutlinedButton(
                    onClick = {
                        if (digits.isEmpty()) return@OutlinedButton
                        val uri = if (replyTemplate.isBlank()) {
                            Uri.parse("https://api.whatsapp.com/send?phone=$digits")
                        } else {
                            Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=${Uri.encode(replyTemplate)}")
                        }
                        val targetPackage = if (waBadge == "WA Biz" || waBadge == "WA Biz Dual") {
                            "com.whatsapp.w4b"
                        } else {
                            "com.whatsapp"
                        }
                        val targetedIntent = Intent(Intent.ACTION_VIEW, uri).setPackage(targetPackage)
                        runCatching { context.startActivity(targetedIntent) }
                            .onFailure {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            }
                    },
                    border = BorderStroke(1.dp, QrfColors.Border),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.height(28.dp)
                ) {
                    Text(
                        text = "Reply on WA",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.AccentPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun PickPhoneNumberDialog(
    contact: PickedContactNumbers,
    listType: CallListType,
    onDismiss: () -> Unit,
    onSelectNumber: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = {
            Text(
                text = "Add ${contact.displayName.ifBlank { "contact" }} to ${
                    if (listType == CallListType.ALLOW) "Allow" else "Block"
                } list"
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select which number to add:")
                contact.numbers.forEach { number ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = QrfColors.SurfaceElevated,
                        border = BorderStroke(1.dp, QrfColors.Border),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectNumber(number) }
                    ) {
                        Text(
                            text = number,
                            style = MaterialTheme.typography.titleSmall,
                            color = QrfColors.TextPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = QrfColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun RepeatCallerConfigDialog(
    current: RepeatCallerConfig,
    onDismiss: () -> Unit,
    onSave: (thresholdCalls: Int, windowMinutes: Int) -> Unit
) {
    var thresholdInput by remember { mutableStateOf(current.thresholdCalls.toString()) }
    var windowInput by remember { mutableStateOf(current.windowMinutes.toString()) }
    val thresholdPresets = listOf(3, 5, 7)
    val windowPresets = listOf(5, 15, 30)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Repeat-caller breakthrough") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Default: 5 calls within 15 minutes.")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(thresholdPresets) { calls ->
                        FilterChip(
                            selected = thresholdInput == calls.toString(),
                            onClick = { thresholdInput = calls.toString() },
                            label = { Text("$calls calls") },
                            colors = callFilterChipColors()
                        )
                    }
                }
                OutlinedTextField(
                    value = thresholdInput,
                    onValueChange = { thresholdInput = it.filter(Char::isDigit) },
                    label = { Text("Threshold calls (min 1)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = callTextFieldColors()
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(windowPresets) { mins ->
                        FilterChip(
                            selected = windowInput == mins.toString(),
                            onClick = { windowInput = mins.toString() },
                            label = { Text("${mins}m") },
                            colors = callFilterChipColors()
                        )
                    }
                }
                OutlinedTextField(
                    value = windowInput,
                    onValueChange = { windowInput = it.filter(Char::isDigit) },
                    label = { Text("Window minutes (min 1)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = callTextFieldColors()
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = QrfColors.TextSecondary)
            }
        },
        confirmButton = {
            val calls = thresholdInput.toIntOrNull()
            val window = windowInput.toIntOrNull()
            val valid = calls != null && calls >= 1 && window != null && window >= 1
            Button(
                onClick = { if (valid) onSave(calls!!, window!!) },
                enabled = valid,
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

@Composable
private fun AutoSmsConfigDialog(
    current: AutoSmsConfig,
    onDismiss: () -> Unit,
    onSave: (template: String, cooldownMinutes: Int) -> Unit
) {
    var templateInput by remember { mutableStateOf(current.template) }
    var cooldownInput by remember { mutableStateOf(current.cooldownMinutes.toString()) }
    val cooldownPresets = listOf(0, 15, 30, 60)
    val templateValid = templateInput.isNotBlank()
    val cooldown = cooldownInput.toIntOrNull()
    val cooldownValid = cooldown != null && cooldown >= 0
    val valid = templateValid && cooldownValid

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Auto-SMS settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Sent once per cooldown window (default 30 min) to screened callers, never to blocked numbers or shortcodes.")
                OutlinedTextField(
                    value = templateInput,
                    onValueChange = { templateInput = it },
                    label = { Text("SMS message") },
                    isError = !templateValid,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    colors = callTextFieldColors()
                )
                if (!templateValid) {
                    Text(
                        text = "SMS message cannot be blank.",
                        style = MaterialTheme.typography.labelMedium,
                        color = QrfColors.AccentDanger
                    )
                }
                TextButton(
                    onClick = { templateInput = QrfPreferences.DEFAULT_AUTO_SMS_TEMPLATE },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text("Use default template", color = QrfColors.AccentPrimary)
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(cooldownPresets) { mins ->
                        FilterChip(
                            selected = cooldownInput == mins.toString(),
                            onClick = { cooldownInput = mins.toString() },
                            label = { Text("${mins}m") },
                            colors = callFilterChipColors()
                        )
                    }
                }
                OutlinedTextField(
                    value = cooldownInput,
                    onValueChange = { cooldownInput = it.filter(Char::isDigit) },
                    label = { Text("Cooldown minutes (min 0)") },
                    isError = !cooldownValid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    colors = callTextFieldColors()
                )
                if (!cooldownValid) {
                    Text(
                        text = "Enter a cooldown of 0 minutes or more.",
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
                onClick = { if (valid) onSave(templateInput, cooldown!!) },
                enabled = valid,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CountryCodeCard(
    configuredOverride: String,
    effectiveCountryCode: String,
    onEdit: () -> Unit,
    onClearOverride: () -> Unit
) {
    val isManual = configuredOverride.isNotBlank()
    QrfCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Default country code",
                        style = MaterialTheme.typography.titleMedium,
                        color = QrfColors.TextPrimary,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    StatusPill(
                        text = if (isManual) "Manual ($effectiveCountryCode)" else "Auto ($effectiveCountryCode)",
                        textColor = if (isManual) QrfColors.AccentPrimary else QrfColors.AccentHealthy,
                        backgroundColor = if (isManual) QrfColors.AccentPrimaryMuted else QrfColors.AccentHealthyMuted,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isManual) {
                        "Manual override active for local numbers (e.g. 0801... → ${effectiveCountryCode}801...)"
                    } else {
                        "Auto-detected from SIM/network ISO for local numbers (e.g. 0801... → ${effectiveCountryCode}801...)"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                onClick = onEdit,
                contentPadding = PaddingValues(0.dp)
            ) {
                Text(
                    text = if (isManual) "Change override" else "Set manual override",
                    color = QrfColors.AccentPrimary,
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (isManual) {
                TextButton(
                    onClick = onClearOverride,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "Reset to Auto",
                        color = QrfColors.TextSecondary,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@Composable
private fun CountryCodeDialog(
    currentOverride: String,
    effectiveCountryCode: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var input by remember { mutableStateOf(currentOverride) }
    val presets = listOf("", "+234", "+233", "+254", "+27", "+44", "+1", "+91", "+971")
    val normalized = CountryCodeResolver.normalizeOverrideInput(input)
    val valid = normalized != null

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = QrfColors.Surface,
        titleContentColor = QrfColors.TextPrimary,
        textContentColor = QrfColors.TextSecondary,
        title = { Text("Default country code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Leave blank to auto-detect from SIM/network (currently $effectiveCountryCode), or enter + followed by 1–3 digits.")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(presets) { preset ->
                        val selected = normalized == preset
                        FilterChip(
                            selected = selected,
                            onClick = { input = preset },
                            label = { Text(if (preset.isEmpty()) "Auto" else preset) },
                            colors = callFilterChipColors()
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Country dial code (optional)") },
                    placeholder = { Text("Auto (or +234, +44, +1)") },
                    isError = !valid,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                    colors = callTextFieldColors()
                )
                if (!valid) {
                    Text(
                        text = "Enter + followed by 1 to 3 digits (e.g. +234), or leave blank for Auto.",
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
                onClick = { if (valid) onSave(input) },
                enabled = valid,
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

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun resolveContactNumbers(
    context: Context,
    contactUri: Uri,
    defaultCountryCode: String
): PickedContactNumbers? = runCatching {
    val resolver = context.contentResolver
    var contactId: String? = null
    var contactName = ""

    resolver.query(
        contactUri,
        arrayOf(
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME
        ),
        null,
        null,
        null
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
            if (idIdx >= 0) contactId = cursor.getString(idIdx)
            if (nameIdx >= 0) contactName = cursor.getString(nameIdx).orEmpty()
        }
    }

    val id = contactId ?: return@runCatching null
    val normalizedNumbers = LinkedHashSet<String>()
    resolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        arrayOf(
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        ),
        "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
        arrayOf(id),
        null
    )?.use { phoneCursor ->
        val numIdx = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        val nameIdx = phoneCursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        while (phoneCursor.moveToNext()) {
            if (contactName.isBlank() && nameIdx >= 0) {
                contactName = phoneCursor.getString(nameIdx).orEmpty()
            }
            if (numIdx >= 0) {
                val raw = phoneCursor.getString(numIdx)
                val normalized = PhoneNormalizer.normalize(raw, defaultCountryCode)
                if (normalized != null) {
                    normalizedNumbers += normalized
                }
            }
        }
    }

    PickedContactNumbers(
        displayName = contactName.trim(),
        numbers = normalizedNumbers.toList()
    )
}.getOrNull()

private fun CallMode.shortLabel(): String = when (this) {
    CallMode.ALLOW_LIST_ONLY -> "Allow-list"
    CallMode.BLOCK_LIST -> "Block-list"
    CallMode.SILENCE_ALL -> "Silence all"
}

private fun CallMode.description(): String = when (this) {
    CallMode.ALLOW_LIST_ONLY -> "Only allow-listed numbers and optional saved contacts ring; others are screened."
    CallMode.BLOCK_LIST -> "All callers ring except numbers on your Block list."
    CallMode.SILENCE_ALL -> "Silence all callers except Repeat-Caller breakthroughs (Block list still applies)."
}

private fun CallDecision.badgeStyle(): Triple<String, androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color> =
    when (this) {
        CallDecision.ALLOWED_ALLOWLIST -> Triple("Allowed", QrfColors.AccentHealthy, QrfColors.AccentHealthyMuted)
        CallDecision.ALLOWED_REPEAT -> Triple("Breakthrough", QrfColors.AccentPrimary, QrfColors.AccentPrimaryMuted)
        CallDecision.SILENCED -> Triple("Silenced", QrfColors.AccentWarning, QrfColors.AccentWarningMuted)
        CallDecision.REJECTED -> Triple("Rejected", QrfColors.AccentDanger, QrfColors.DangerSurface)
        CallDecision.FAIL_OPEN -> Triple("Fail-open", QrfColors.TextSecondary, QrfColors.SurfaceElevated)
    }

@Composable
private fun callSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = QrfColors.Background,
    checkedTrackColor = QrfColors.AccentPrimary,
    uncheckedThumbColor = QrfColors.TextSecondary,
    uncheckedTrackColor = QrfColors.SurfaceElevated,
    uncheckedBorderColor = QrfColors.Border
)

@Composable
private fun callFilterChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = QrfColors.SurfaceElevated,
    labelColor = QrfColors.TextSecondary,
    selectedContainerColor = QrfColors.AccentPrimaryMuted,
    selectedLabelColor = QrfColors.AccentPrimary
)

@Composable
private fun callTextFieldColors() = OutlinedTextFieldDefaults.colors(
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
