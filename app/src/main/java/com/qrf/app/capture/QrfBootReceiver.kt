package com.qrf.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.qrf.app.QrfApplication
import com.qrf.app.ui.edge.LazyEdgePanelService
import kotlinx.coroutines.launch

/**
 * Restores QRF's NotificationListener binding, Keep-Alive service, Edge Panel, and database
 * snapshot after device boot or app update.
 */
class QrfBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appContext = context.applicationContext
        QrfNotificationListenerService.requestRebindIfEnabled(appContext)

        val container = (appContext as? QrfApplication)?.container ?: return
        val settings = container.preferences.settings.value
        QrfKeepAliveService.syncServiceState(appContext, settings.backgroundKeepAliveEnabled)
        LazyEdgePanelService.syncServiceState(appContext, settings.edgePanelEnabled)

        if (appContext.getSystemService(UserManager::class.java)?.isUserUnlocked != false) {
            val pendingResult = goAsync()
            container.backgroundScope.launch {
                try {
                    runCatching {
                        container.database
                        container.callRepository.refreshSnapshot()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
