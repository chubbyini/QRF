package com.qrf.app.capture

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.qrf.app.QrfApplication
import com.qrf.app.R
import com.qrf.app.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Minimal silent foreground service (specialUse) that keeps QRF's process alive on aggressive
 * OEM battery managers while NotificationListener or CallScreening is active.
 */
class QrfKeepAliveService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        (application as? QrfApplication)?.container?.alertNotifier?.ensureChannels()
        val spec = buildKeepAliveSpec()
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            spec.notificationId,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, spec.channelId)
            .setSmallIcon(spec.smallIconRes)
            .setContentTitle(getString(R.string.keep_alive_notification_title))
            .setContentText(getString(R.string.keep_alive_notification_text))
            .setOngoing(spec.ongoing)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setVisibility(spec.visibility)
            .setContentIntent(contentIntent)
            .build()

        val startedForeground = runCatching {
            ServiceCompat.startForeground(
                this,
                spec.notificationId,
                notification,
                foregroundServiceTypeForSdk(Build.VERSION.SDK_INT)
            )
        }.isSuccess
        if (!startedForeground) {
            setRunningState(false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null && !shouldRunKeepAlive(this)) {
            setRunningState(false)
            stopSelf()
            return START_NOT_STICKY
        }
        setRunningState(true)
        return START_STICKY
    }

    override fun onDestroy() {
        setRunningState(false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    data class KeepAliveSpec(
        val notificationId: Int,
        val channelId: String,
        val smallIconRes: Int,
        val title: String,
        val text: String,
        val ongoing: Boolean,
        val visibility: Int
    )

    companion object {
        private const val NOTIFICATION_ID = 60_001

        @Volatile
        var isRunning: Boolean = false
            private set

        private val _runningState = MutableStateFlow(false)
        val runningState: StateFlow<Boolean> = _runningState.asStateFlow()

        private fun setRunningState(running: Boolean) {
            isRunning = running
            _runningState.value = running
        }

        fun buildKeepAliveSpec(): KeepAliveSpec = KeepAliveSpec(
            notificationId = NOTIFICATION_ID,
            channelId = QrfAlertNotifier.CHANNEL_KEEP_ALIVE,
            smallIconRes = R.drawable.ic_qrf_status_compass,
            title = "QRF Active",
            text = "Offline message & call guard running",
            ongoing = true,
            visibility = NotificationCompat.VISIBILITY_SECRET
        )

        fun foregroundServiceTypeForSdk(sdkInt: Int): Int =
            if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }

        fun shouldRunKeepAlive(
            enabled: Boolean,
            listenerEnabled: Boolean,
            callScreeningHeld: Boolean
        ): Boolean = enabled && (listenerEnabled || callScreeningHeld)

        fun shouldRunKeepAlive(context: Context): Boolean {
            val appContext = context.applicationContext
            val enabled = (appContext as? QrfApplication)
                ?.container
                ?.preferences
                ?.settings
                ?.value
                ?.backgroundKeepAliveEnabled
                ?: false
            return shouldRunKeepAlive(
                enabled = enabled,
                listenerEnabled = NotificationHealthMonitor.isNotificationListenerEnabled(appContext),
                callScreeningHeld = NotificationHealthMonitor.isCallScreeningRoleHeld(appContext)
            )
        }

        fun syncServiceState(context: Context, enabled: Boolean) {
            val appContext = context.applicationContext
            val shouldRun = shouldRunKeepAlive(
                enabled = enabled,
                listenerEnabled = NotificationHealthMonitor.isNotificationListenerEnabled(appContext),
                callScreeningHeld = NotificationHealthMonitor.isCallScreeningRoleHeld(appContext)
            )
            val serviceIntent = Intent(appContext, QrfKeepAliveService::class.java)
            if (shouldRun) {
                runCatching {
                    ContextCompat.startForegroundService(appContext, serviceIntent)
                }
            } else {
                runCatching {
                    appContext.stopService(serviceIntent)
                }
            }
        }
    }
}
