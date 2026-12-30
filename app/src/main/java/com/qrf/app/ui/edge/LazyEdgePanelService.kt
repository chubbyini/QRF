package com.qrf.app.ui.edge

import android.app.Service
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.os.PersistableBundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.qrf.app.QrfApplication
import com.qrf.app.capture.InMemoryReplyCache
import com.qrf.app.capture.QrfAlertNotifier
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.MainActivity
import com.qrf.app.ui.components.LaneBadge
import com.qrf.app.ui.components.QrfIcons
import com.qrf.app.ui.components.SourceAccountBadge
import com.qrf.app.ui.components.displayLabel
import com.qrf.app.ui.components.formatTimestamp
import com.qrf.app.ui.components.nextMode
import com.qrf.app.ui.lock.AppLockPolicy
import com.qrf.app.ui.theme.QrfColors
import com.qrf.app.ui.theme.QrfTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.math.abs

enum class EdgePanelFilter(val label: String) {
    ALL("All"),
    URGENT("Urgent"),
    WORK("Work")
}

sealed interface EdgePanelState {
    data object BlankLocked : EdgePanelState
    data class Unlocked(
        val conversations: List<ConversationSummary>,
        val focusMode: FocusMode
    ) : EdgePanelState

    companion object {
        fun fromLock(
            appLockEnabled: Boolean,
            conversations: List<ConversationSummary> = emptyList(),
            focusMode: FocusMode = FocusMode.ALL
        ): EdgePanelState = if (appLockEnabled) {
            BlankLocked
        } else {
            Unlocked(
                conversations = conversations,
                focusMode = focusMode
            )
        }

        fun filterConversations(
            conversations: List<ConversationSummary>,
            filter: EdgePanelFilter,
            nowMs: Long = System.currentTimeMillis()
        ): List<ConversationSummary> = conversations
            .asSequence()
            .filter { summary ->
                val snoozedUntil = summary.conversation.snoozedUntil
                snoozedUntil == null || snoozedUntil <= nowMs
            }
            .filter { summary ->
                when (filter) {
                    EdgePanelFilter.ALL -> true
                    EdgePanelFilter.URGENT ->
                        summary.conversation.lane == Lane.URGENT ||
                            (!summary.conversation.laneOverridden && summary.hasUrgentMessage)
                    EdgePanelFilter.WORK -> summary.conversation.lane == Lane.WORK
                }
            }
            .sortedWith(
                compareByDescending<ConversationSummary> { it.conversation.pinned }
                    .thenByDescending { it.conversation.lastMessageAt }
            )
            .toList()
    }
}

private class EdgePanelLifecycleOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore
        get() = store

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun onCreate() {
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun onDestroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
    }
}

/**
 * Lightweight movable Edge Panel handle using SYSTEM_ALERT_WINDOW.
 * Only the small handle View stays attached while idle; the Compose drawer inflates
 * lazily on swipe/tap and is torn down on close.
 *
 * When App Lock is enabled, the drawer renders a completely blank #0B1020 surface
 * containing only an Unlock button.
 */
class LazyEdgePanelService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var handleView: View? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelView: ComposeView? = null
    private var panelLifecycleOwner: EdgePanelLifecycleOwner? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var observingSettings = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as? QrfApplication
        if (app == null || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val settings = app.container.preferences.settings.value
        if (!settings.edgePanelEnabled) {
            stopSelf()
            return START_NOT_STICKY
        }

        attachHandle(settings.edgePanelOnRight, settings.edgePanelVerticalFraction, app.container.preferences)
        observeSettings(app.container.preferences)
        return START_STICKY
    }

    override fun onDestroy() {
        closePanel()
        removeHandle()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeSettings(preferences: QrfPreferences) {
        if (observingSettings) return
        observingSettings = true
        serviceScope.launch {
            preferences.settings.collect { settings ->
                if (!settings.edgePanelEnabled || !Settings.canDrawOverlays(this@LazyEdgePanelService)) {
                    stopSelf()
                    return@collect
                }
                updateHandleLayout(settings.edgePanelOnRight, settings.edgePanelVerticalFraction)
                updatePanelSecureFlag(settings.appLockEnabled, settings.flagSecureEnabled)
            }
        }
    }

    private fun attachHandle(
        onRight: Boolean,
        verticalFraction: Float,
        preferences: QrfPreferences
    ) {
        val wm = windowManager ?: return
        if (handleView != null) {
            updateHandleLayout(onRight, verticalFraction)
            return
        }

        val density = resources.displayMetrics.density
        val widthPx = (HANDLE_WIDTH_DP * density).toInt()
        val heightPx = (HANDLE_HEIGHT_DP * density).toInt()
        val screenHeight = resources.displayMetrics.heightPixels
        val yPx = ((screenHeight - heightPx) * verticalFraction.coerceIn(0f, 1f)).toInt()

        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (onRight) Gravity.END else Gravity.START
            y = yPx
        }

        val pill = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 8f * density
                setColor(HANDLE_COLOR)
                setStroke((1f * density).toInt().coerceAtLeast(1), HANDLE_BORDER_COLOR)
            }
            contentDescription = "QRF Edge Panel handle"
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val swipeThreshold = (SWIPE_OPEN_DP * density)
        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var draggingVertically = false

        pill.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = params.y
                    draggingVertically = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!draggingVertically && abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        draggingVertically = true
                    }
                    if (draggingVertically) {
                        val maxY = (resources.displayMetrics.heightPixels - heightPx).coerceAtLeast(0)
                        params.y = (startY + dy.toInt()).coerceIn(0, maxY)
                        runCatching { wm.updateViewLayout(pill, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (draggingVertically) {
                        val maxY = (resources.displayMetrics.heightPixels - heightPx).coerceAtLeast(1)
                        preferences.edgePanelVerticalFraction = (params.y.toFloat() / maxY).coerceIn(0f, 1f)
                    } else {
                        val isRightEdge = preferences.settings.value.edgePanelOnRight
                        val swipedInward = if (isRightEdge) dx < -swipeThreshold else dx > swipeThreshold
                        val isTap = abs(dx) < touchSlop && abs(dy) < touchSlop
                        if (swipedInward || isTap) {
                            openPanel()
                        }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        val added = runCatching {
            wm.addView(pill, params)
            true
        }.getOrDefault(false)
        if (added) {
            handleView = pill
            handleParams = params
        }
    }

    private fun updateHandleLayout(onRight: Boolean, verticalFraction: Float) {
        val wm = windowManager ?: return
        val view = handleView ?: return
        val params = handleParams ?: return
        val maxY = (resources.displayMetrics.heightPixels - params.height).coerceAtLeast(0)
        params.gravity = Gravity.TOP or if (onRight) Gravity.END else Gravity.START
        params.y = (maxY * verticalFraction.coerceIn(0f, 1f)).toInt()
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun removeHandle() {
        val view = handleView ?: return
        runCatching { windowManager?.removeView(view) }
        handleView = null
        handleParams = null
    }

    private fun openPanel() {
        val app = application as? QrfApplication ?: return
        val wm = windowManager ?: return
        if (panelView != null) return

        val container = app.container
        val owner = EdgePanelLifecycleOwner().also { it.onCreate() }
        val composeView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                QrfTheme {
                    EdgePanelOverlayContent(
                        preferences = container.preferences,
                        repository = container.messageRepository,
                        replyCache = container.replyCache,
                        onClose = ::closePanel,
                        onUnlock = {
                            closePanel()
                            launchMainActivity()
                        },
                        onOpenApp = {
                            closePanel()
                            launchMainActivity()
                        },
                        onOpenConversation = { conversationId ->
                            closePanel()
                            launchMainActivity(conversationId)
                        }
                    )
                }
            }
        }

        val settings = container.preferences.settings.value
        val secureFlag = if (AppLockPolicy.shouldEnableFlagSecure(settings.appLockEnabled, settings.flagSecureEnabled)) {
            WindowManager.LayoutParams.FLAG_SECURE
        } else {
            0
        }

        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or secureFlag,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        val added = runCatching {
            wm.addView(composeView, params)
            true
        }.getOrDefault(false)
        if (added) {
            panelLifecycleOwner = owner
            panelView = composeView
            panelParams = params
        } else {
            owner.onDestroy()
        }
    }

    private fun updatePanelSecureFlag(appLockEnabled: Boolean, flagSecureEnabled: Boolean) {
        val wm = windowManager ?: return
        val view = panelView ?: return
        val params = panelParams ?: return
        val wantSecure = AppLockPolicy.shouldEnableFlagSecure(appLockEnabled, flagSecureEnabled)
        val hasSecure = (params.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        if (wantSecure == hasSecure) return
        params.flags = if (wantSecure) {
            params.flags or WindowManager.LayoutParams.FLAG_SECURE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
        }
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun closePanel() {
        val view = panelView
        val owner = panelLifecycleOwner
        panelView = null
        panelLifecycleOwner = null
        panelParams = null
        if (view != null) {
            view.disposeComposition()
            runCatching { windowManager?.removeView(view) }
        }
        owner?.onDestroy()
    }

    private fun launchMainActivity(conversationId: Long? = null) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (conversationId != null && conversationId > 0L) {
                putExtra(QrfAlertNotifier.EXTRA_CONVERSATION_ID, conversationId)
            }
        }
        runCatching { startActivity(intent) }
    }

    companion object {
        private const val HANDLE_WIDTH_DP = 14f
        private const val HANDLE_HEIGHT_DP = 88f
        private const val SWIPE_OPEN_DP = 24f
        private const val HANDLE_COLOR = 0xAA60A5FA.toInt()
        private const val HANDLE_BORDER_COLOR = 0xFF161D33.toInt()

        fun syncServiceState(context: Context, enabled: Boolean) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, LazyEdgePanelService::class.java)
            if (enabled && Settings.canDrawOverlays(appContext)) {
                runCatching { appContext.startService(intent) }
            } else {
                runCatching { appContext.stopService(intent) }
            }
        }
    }
}

@Composable
private fun EdgePanelOverlayContent(
    preferences: QrfPreferences,
    repository: MessageRepository,
    replyCache: InMemoryReplyCache,
    onClose: () -> Unit,
    onUnlock: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenConversation: (Long) -> Unit
) {
    val settings by preferences.settings.collectAsState()
    val conversationsFlow = remember(settings.appLockEnabled, repository) {
        if (settings.appLockEnabled) {
            flowOf(emptyList())
        } else {
            repository.observeConversations()
        }
    }
    val conversations by conversationsFlow.collectAsState(initial = emptyList())
    val state = EdgePanelState.fromLock(
        appLockEnabled = settings.appLockEnabled,
        conversations = conversations,
        focusMode = settings.focusMode
    )

    when (state) {
        EdgePanelState.BlankLocked -> {
            // Hard privacy invariant: completely blank #0B1020 surface with ONLY an Unlock button.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(QrfColors.Background)
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() },
                        onClick = onClose
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    OutlinedButton(
                        onClick = onUnlock,
                        border = BorderStroke(1.dp, QrfColors.Border),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = QrfColors.TextPrimary)
                    ) {
                        Text("Unlock")
                    }
                }
            }
        }
        is EdgePanelState.Unlocked -> {
            UnlockedEdgeDrawer(
                state = state,
                onRight = settings.edgePanelOnRight,
                repository = repository,
                replyCache = replyCache,
                onCycleFocus = { preferences.focusMode = state.focusMode.nextMode() },
                onClose = onClose,
                onOpenApp = onOpenApp,
                onOpenConversation = onOpenConversation
            )
        }
    }
}

@Composable
private fun UnlockedEdgeDrawer(
    state: EdgePanelState.Unlocked,
    onRight: Boolean,
    repository: MessageRepository,
    replyCache: InMemoryReplyCache,
    onCycleFocus: () -> Unit,
    onClose: () -> Unit,
    onOpenApp: () -> Unit,
    onOpenConversation: (Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedFilter by remember { mutableStateOf(EdgePanelFilter.ALL) }
    val nowMs = remember(state.conversations) { System.currentTimeMillis() }
    val filteredThreads = remember(state.conversations, selectedFilter, nowMs) {
        EdgePanelState.filterConversations(state.conversations, selectedFilter, nowMs)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onClose
                )
        )
        Surface(
            modifier = Modifier
                .align(if (onRight) Alignment.CenterEnd else Alignment.CenterStart)
                .fillMaxHeight()
                .width(320.dp),
            color = QrfColors.Background,
            border = BorderStroke(1.dp, QrfColors.Border)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .imePadding()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = onCycleFocus) {
                        Text(
                            text = state.focusMode.displayLabel(),
                            color = QrfColors.AccentPrimary,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = QrfIcons.Close,
                            contentDescription = "Close Edge Panel",
                            tint = QrfColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                HorizontalDivider(color = QrfColors.Border)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    EdgePanelFilter.entries.forEach { filter ->
                        val selected = selectedFilter == filter
                        FilterChip(
                            selected = selected,
                            onClick = { selectedFilter = filter },
                            label = {
                                Text(
                                    text = filter.label,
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
                                selectedBorderColor = QrfColors.AccentPrimary.copy(alpha = 0.45f)
                            )
                        )
                    }
                }

                if (filteredThreads.isEmpty()) {
                    val emptyText = when (selectedFilter) {
                        EdgePanelFilter.ALL -> "No messages yet."
                        EdgePanelFilter.URGENT -> "No urgent threads."
                        EdgePanelFilter.WORK -> "No work threads."
                    }
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = QrfColors.TextSecondary
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredThreads, key = { it.conversation.id }) { summary ->
                            EdgeThreadCard(
                                summary = summary,
                                replyCache = replyCache,
                                onOpenConversation = { onOpenConversation(summary.conversation.id) },
                                onCopyOtp = {
                                    scope.launch {
                                        val latestOtp = repository.observeMessages(summary.conversation.id)
                                            .first()
                                            .lastOrNull { !it.detectedOtp.isNullOrBlank() && it.deletedAt == null }
                                            ?.detectedOtp
                                        if (latestOtp != null) {
                                            copySensitiveOtp(context, latestOtp)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = onOpenApp,
                    border = BorderStroke(1.dp, QrfColors.Border),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open QRF", color = QrfColors.TextPrimary)
                }
            }
        }
    }
}

@Composable
private fun EdgeThreadCard(
    summary: ConversationSummary,
    replyCache: InMemoryReplyCache,
    onOpenConversation: () -> Unit,
    onCopyOtp: () -> Unit
) {
    val context = LocalContext.current
    var showReply by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var replyStatus by remember { mutableStateOf<String?>(null) }
    val canReply = remember(summary.conversation.sourceAccountId, summary.conversation.threadKey) {
        replyCache.hasReply(summary.conversation.sourceAccountId, summary.conversation.threadKey)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = QrfColors.Surface,
        border = BorderStroke(1.dp, QrfColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenConversation)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SourceAccountBadge(badge = summary.sourceBadge)
                LaneBadge(lane = summary.conversation.lane)
                Spacer(modifier = Modifier.weight(1f))
                val timestamp = formatTimestamp(summary.conversation.lastMessageAt)
                if (timestamp.isNotEmpty()) {
                    Text(
                        text = timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = QrfColors.TextSecondary
                    )
                }
            }
            Text(
                text = summary.conversation.title,
                style = MaterialTheme.typography.titleSmall,
                color = QrfColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val preview = summary.lastMessageText.orEmpty()
            if (preview.isNotBlank()) {
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodyMedium,
                    color = QrfColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (summary.hasOtp) {
                    TextButton(onClick = onCopyOtp) {
                        Icon(
                            imageVector = QrfIcons.Copy,
                            contentDescription = null,
                            tint = QrfColors.AccentHealthy,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Copy OTP", color = QrfColors.AccentHealthy, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (canReply) {
                    TextButton(onClick = { showReply = !showReply }) {
                        Text("Reply", color = QrfColors.AccentPrimary, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (showReply && canReply) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("Reply") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = QrfColors.AccentPrimary,
                            unfocusedBorderColor = QrfColors.Border,
                            focusedTextColor = QrfColors.TextPrimary,
                            unfocusedTextColor = QrfColors.TextPrimary
                        )
                    )
                    Button(
                        onClick = {
                            val sent = replyCache.sendReply(
                                context = context.applicationContext,
                                sourceAccountId = summary.conversation.sourceAccountId,
                                threadKey = summary.conversation.threadKey,
                                replyText = draft.trim()
                            )
                            if (sent) {
                                draft = ""
                                showReply = false
                                replyStatus = "Sent"
                            } else {
                                replyStatus = "Reply expired"
                            }
                        },
                        enabled = draft.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = QrfColors.AccentPrimary,
                            contentColor = QrfColors.Background
                        )
                    ) {
                        Icon(imageVector = QrfIcons.Send, contentDescription = "Send", modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (replyStatus != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = replyStatus.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = QrfColors.TextSecondary
                )
            }
        }
    }
}

private fun copySensitiveOtp(context: Context, otp: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText("OTP", otp)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}
