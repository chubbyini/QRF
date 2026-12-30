package com.qrf.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.qrf.app.AppContainer
import com.qrf.app.QrfApplication
import com.qrf.app.data.worker.SitrepWorker
import com.qrf.app.ui.CallsViewModel
import com.qrf.app.ui.RulesViewModel
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.screens.CallsScreen
import com.qrf.app.ui.screens.DeletedScreen
import com.qrf.app.ui.screens.InboxScreen
import com.qrf.app.ui.screens.RulesScreen
import com.qrf.app.ui.screens.SearchScreen
import com.qrf.app.ui.screens.ThreadScreen
import com.qrf.app.ui.theme.QrfColors

enum class QrfTab(
    val label: String,
    val icon: ImageVector
) {
    INBOX("Inbox", QrfIcons.Inbox),
    CALLS("Calls", QrfIcons.Calls),
    DELETED("Deleted", QrfIcons.Deleted),
    SEARCH("Search", QrfIcons.Search),
    RULES("Rules", QrfIcons.Rules)
}

@Composable
fun QrfNavHost(
    container: AppContainer,
    modifier: Modifier = Modifier,
    pendingConversationId: Long? = null,
    onPendingConversationConsumed: () -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableStateOf(QrfTab.INBOX) }
    var openConversationId by rememberSaveable { mutableStateOf<Long?>(null) }
    var persistentBackupStatus by rememberSaveable { mutableStateOf<String?>(null) }
    var persistentBackupError by rememberSaveable { mutableStateOf<String?>(null) }

    val dbVersion by container.databaseVersion.collectAsState()
    val latestSitrep by container.sitrepStore.latest.collectAsState()
    val healthStatus by container.notificationHealthMonitor.status.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(dbVersion) {
        if (dbVersion > 0) {
            openConversationId = null
        }
    }

    LaunchedEffect(pendingConversationId) {
        if (pendingConversationId != null && pendingConversationId > 0L) {
            openConversationId = pendingConversationId
            onPendingConversationConsumed()
        }
    }

    val navScope = rememberCoroutineScope()
    val rulesViewModel = remember(container, navScope, dbVersion) {
        RulesViewModel(
            repository = container.messageRepository,
            preferences = container.preferences,
            healthStatus = container.notificationHealthMonitor.status,
            onRefreshHealth = { container.notificationHealthMonitor.refresh() },
            scope = navScope,
            mutationScope = container.backgroundScope,
            onSitrepTimeChanged = { newTime ->
                SitrepWorker.scheduleDaily(container.appContext, newTime, replaceExisting = true)
            },
            onRunSitrepNow = {
                runCatching {
                    val app = context.applicationContext as? QrfApplication
                        ?: error("Application unavailable")
                    val summary = SitrepWorker.generateAndPostNow(app)
                    "Daily SITREP updated: ${summary.formatNotificationText()}"
                }
            },
            onHistoryErased = { container.sitrepStore.clear() },
            onBackupNoticeChanged = { status, error ->
                persistentBackupStatus = status
                persistentBackupError = error
            },
            initialBackupStatusMessage = persistentBackupStatus,
            initialBackupErrorMessage = persistentBackupError
        )
    }
    val callsViewModel = remember(container, navScope, dbVersion) {
        CallsViewModel(
            repository = container.callRepository,
            preferences = container.preferences,
            scope = navScope,
            mutationScope = container.backgroundScope
        )
    }

    if (openConversationId != null) {
        BackHandler {
            openConversationId = null
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = QrfColors.Background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (openConversationId == null) {
                Column {
                    HorizontalDivider(color = QrfColors.Border)
                    NavigationBar(
                        containerColor = QrfColors.Surface,
                        contentColor = QrfColors.TextPrimary,
                        tonalElevation = 0.dp
                    ) {
                        QrfTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(21.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = QrfColors.AccentPrimary,
                                    selectedTextColor = QrfColors.AccentPrimary,
                                    indicatorColor = QrfColors.AccentPrimaryMuted,
                                    unselectedIconColor = QrfColors.TextSecondary,
                                    unselectedTextColor = QrfColors.TextSecondary
                                )
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val threadId = openConversationId
            if (threadId != null) {
                ThreadScreen(
                    conversationId = threadId,
                    repository = container.messageRepository,
                    replyCache = container.replyCache,
                    mutationScope = container.backgroundScope,
                    onBack = { openConversationId = null }
                )
            } else {
                when (selectedTab) {
                    QrfTab.INBOX -> InboxScreen(
                        repository = container.messageRepository,
                        preferences = container.preferences,
                        mutationScope = container.backgroundScope,
                        onOpenThread = { openConversationId = it },
                        latestSitrep = latestSitrep,
                        onDismissSitrep = { container.sitrepStore.clear() },
                        healthStatus = healthStatus,
                        onRefreshHealth = { container.notificationHealthMonitor.refresh() }
                    )
                    QrfTab.CALLS -> CallsScreen(
                        viewModel = callsViewModel,
                        healthStatus = healthStatus,
                        onRefreshHealth = { container.notificationHealthMonitor.refresh() }
                    )
                    QrfTab.DELETED -> DeletedScreen(
                        repository = container.messageRepository,
                        onOpenThread = { openConversationId = it }
                    )
                    QrfTab.SEARCH -> SearchScreen(
                        repository = container.messageRepository,
                        onOpenThread = { openConversationId = it }
                    )
                    QrfTab.RULES -> RulesScreen(
                        viewModel = rulesViewModel,
                        backupManager = container.backupManager
                    )
                }
            }
        }
    }
}
