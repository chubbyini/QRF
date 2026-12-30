package com.qrf.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import com.qrf.app.QrfApplication
import com.qrf.app.capture.QrfAlertNotifier
import com.qrf.app.capture.QrfKeepAliveService
import com.qrf.app.capture.QrfNotificationListenerService
import com.qrf.app.ui.edge.LazyEdgePanelService
import com.qrf.app.ui.lock.AppLockGate
import com.qrf.app.ui.lock.AppLockPolicy
import com.qrf.app.ui.navigation.QrfNavHost
import com.qrf.app.ui.theme.QrfTheme

class MainActivity : FragmentActivity() {

    private var isUnlocked by mutableStateOf(false)
    private var isAuthenticating = false
    private var pendingConversationId by mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(SCRIM_COLOR),
            navigationBarStyle = SystemBarStyle.dark(SCRIM_COLOR)
        )
        val container = (application as QrfApplication).container
        val initialSettings = container.preferences.settings.value
        isUnlocked = savedInstanceState?.getBoolean(KEY_IS_UNLOCKED, !initialSettings.appLockEnabled)
            ?: !initialSettings.appLockEnabled

        pendingConversationId = if (savedInstanceState != null) {
            savedInstanceState.getLong(KEY_PENDING_CONVERSATION_ID, -1L).takeIf { it > 0L }
        } else {
            extractConversationId(intent)
        }

        applyFlagSecure(
            AppLockPolicy.shouldEnableFlagSecure(
                appLockEnabled = initialSettings.appLockEnabled,
                flagSecureEnabled = initialSettings.flagSecureEnabled
            )
        )

        if (initialSettings.edgePanelEnabled) {
            LazyEdgePanelService.syncServiceState(this, enabled = true)
        }

        setContent {
            val settings by container.preferences.settings.collectAsState()
            val secureEnabled = AppLockPolicy.shouldEnableFlagSecure(
                appLockEnabled = settings.appLockEnabled,
                flagSecureEnabled = settings.flagSecureEnabled
            )
            LaunchedEffect(secureEnabled) {
                applyFlagSecure(secureEnabled)
            }
            LaunchedEffect(settings.appLockEnabled) {
                if (!settings.appLockEnabled) {
                    isUnlocked = true
                }
            }

            QrfTheme {
                AppLockGate(
                    activity = this@MainActivity,
                    preferences = container.preferences,
                    isUnlocked = isUnlocked,
                    onUnlocked = { isUnlocked = true },
                    onAuthenticatingChanged = { isAuthenticating = it }
                ) {
                    QrfNavHost(
                        container = container,
                        pendingConversationId = pendingConversationId,
                        onPendingConversationConsumed = { pendingConversationId = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractConversationId(intent)?.let { pendingConversationId = it }
    }

    override fun onResume() {
        super.onResume()
        val container = (application as? QrfApplication)?.container ?: return
        if (!QrfNotificationListenerService.isListenerBound.value) {
            QrfNotificationListenerService.requestRebindIfEnabled(this)
        }
        QrfKeepAliveService.syncServiceState(
            this,
            container.preferences.settings.value.backgroundKeepAliveEnabled
        )
        container.notificationHealthMonitor.refresh()
    }

    override fun onStop() {
        super.onStop()
        val appLockEnabled = (application as? QrfApplication)
            ?.container?.preferences?.settings?.value?.appLockEnabled ?: false
        if (appLockEnabled && !isChangingConfigurations && !isAuthenticating) {
            isUnlocked = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_IS_UNLOCKED, isUnlocked)
        outState.putLong(KEY_PENDING_CONVERSATION_ID, pendingConversationId ?: -1L)
    }

    private fun extractConversationId(source: Intent?): Long? =
        source?.getLongExtra(QrfAlertNotifier.EXTRA_CONVERSATION_ID, -1L)?.takeIf { it > 0L }

    private fun applyFlagSecure(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private companion object {
        const val SCRIM_COLOR = 0xFF0B1020.toInt()
        const val KEY_IS_UNLOCKED = "qrf_app_lock_unlocked"
        const val KEY_PENDING_CONVERSATION_ID = "qrf_pending_conversation_id"
    }
}
