package com.qrf.app.capture

import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

data class HealthStatus(
    val listenerConnected: Boolean,
    val callScreeningHeld: Boolean,
    val batteryExempt: Boolean,
    val dndAccessGranted: Boolean = false,
    val listenerBound: Boolean = false,
    val keepAliveRunning: Boolean = false,
    val lastCapturedAtMs: Long? = null,
    val lastIngestError: String? = null
) {
    val allHealthy: Boolean
        get() = listenerConnected && callScreeningHeld && batteryExempt
}

/**
 * Checks OS permissions and roles required for reliable background capture and call screening.
 * Refresh on resume so returning from system settings immediately updates UI status.
 */
class NotificationHealthMonitor internal constructor(
    private val checkListenerConnected: () -> Boolean,
    private val checkCallScreeningHeld: () -> Boolean,
    private val checkBatteryExempt: () -> Boolean,
    private val checkDndAccessGranted: () -> Boolean = { false },
    private val checkListenerBound: () -> Boolean = { QrfNotificationListenerService.isListenerBound.value },
    private val checkKeepAliveRunning: () -> Boolean = { QrfKeepAliveService.isRunning },
    private val readLastCapturedAtMs: () -> Long? = { QrfNotificationListenerService.lastCapturedAtMs.value },
    private val readLastIngestError: () -> String? = { QrfNotificationListenerService.lastIngestError.value },
    liveTelemetryScope: CoroutineScope? = null
) {
    constructor(context: Context) : this(
        checkListenerConnected = { isNotificationListenerEnabled(context.applicationContext) },
        checkCallScreeningHeld = { isCallScreeningRoleHeld(context.applicationContext) },
        checkBatteryExempt = { isIgnoringBatteryOptimizations(context.applicationContext) },
        checkDndAccessGranted = { isDndAccessGranted(context.applicationContext) },
        liveTelemetryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    )

    private val _status = MutableStateFlow(snapshot())
    val status: StateFlow<HealthStatus> = _status.asStateFlow()

    init {
        liveTelemetryScope?.launch {
            combine(
                QrfKeepAliveService.runningState,
                QrfNotificationListenerService.isListenerBound,
                QrfNotificationListenerService.lastCapturedAtMs,
                QrfNotificationListenerService.lastIngestError
            ) { _, _, _, _ ->
                snapshot()
            }.collect { updated ->
                _status.value = updated
            }
        }
    }

    fun refresh(): HealthStatus {
        val current = snapshot()
        _status.value = current
        return current
    }

    private fun snapshot(): HealthStatus = HealthStatus(
        listenerConnected = runCatching(checkListenerConnected).getOrDefault(false),
        callScreeningHeld = runCatching(checkCallScreeningHeld).getOrDefault(false),
        batteryExempt = runCatching(checkBatteryExempt).getOrDefault(false),
        dndAccessGranted = runCatching(checkDndAccessGranted).getOrDefault(false),
        listenerBound = runCatching(checkListenerBound).getOrDefault(false),
        keepAliveRunning = runCatching(checkKeepAliveRunning).getOrDefault(false),
        lastCapturedAtMs = runCatching(readLastCapturedAtMs).getOrNull(),
        lastIngestError = runCatching(readLastIngestError).getOrNull()
    )

    companion object {
        private const val ENABLED_NOTIFICATION_LISTENERS = "enabled_notification_listeners"

        fun isNotificationListenerEnabled(context: Context): Boolean {
            val raw = Settings.Secure.getString(
                context.contentResolver,
                ENABLED_NOTIFICATION_LISTENERS
            ) ?: return false
            val targetPackage = context.packageName
            val targetClass = QrfNotificationListenerService::class.java.name
            return raw.split(':').any { entry ->
                val component = ComponentName.unflattenFromString(entry)
                component != null &&
                    component.packageName == targetPackage &&
                    component.className == targetClass
            }
        }

        fun isCallScreeningRoleHeld(context: Context): Boolean {
            val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
            return roleManager.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }

        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val powerManager = context.getSystemService(PowerManager::class.java) ?: return false
            return powerManager.isIgnoringBatteryOptimizations(context.packageName)
        }

        fun notificationListenerSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

        fun appDetailsSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }

        fun requestCallScreeningRoleIntent(context: Context): Intent? {
            val roleManager = context.getSystemService(RoleManager::class.java) ?: return null
            if (!roleManager.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) return null
            return roleManager.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)
        }

        fun batteryOptimizationSettingsIntent(): Intent =
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

        fun requestBatteryExemptionIntent(context: Context): Intent {
            val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            return if (direct.resolveActivity(context.packageManager) != null) {
                direct
            } else {
                batteryOptimizationSettingsIntent()
            }
        }

        fun isDndAccessGranted(context: Context): Boolean {
            val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return false
            return notificationManager.isNotificationPolicyAccessGranted
        }

        fun dndAccessSettingsIntent(): Intent =
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    }
}
