package com.qrf.app.capture

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.qrf.app.R
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.ui.MainActivity

/**
 * Posts QRF-owned alerts (VIP Alerts, Snooze reminders, Daily SITREP, and Backup Reminders)
 * with lockscreen redaction when App Lock is enabled (and always-private lockscreen visibility
 * for Backup Reminders).
 */
class QrfAlertNotifier(
    context: Context,
    private val preferences: QrfPreferences
) {
    private val appContext: Context = context.applicationContext
    private val notificationManager = NotificationManagerCompat.from(appContext)

    fun ensureChannels() {
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        manager.deleteNotificationChannel(LEGACY_CHANNEL_VIP_ALERTS)
        val channels = buildChannelSpecs().map { spec ->
            NotificationChannel(
                spec.id,
                appContext.getString(spec.nameResId),
                spec.importance
            ).apply {
                description = spec.description
                lockscreenVisibility = spec.lockscreenVisibility
                setShowBadge(spec.showBadge)
                if (spec.enableVibration) {
                    enableVibration(true)
                } else {
                    enableVibration(false)
                }
                if (!spec.enableSound) {
                    setSound(null, null)
                }
                spec.vibrationPattern?.let { vibrationPattern = it }
            }
        }
        manager.createNotificationChannels(channels)
    }

    fun postVipAlert(
        conversationId: Long?,
        title: String,
        body: String,
        sourceBadge: String? = null
    ): Boolean {
        val appLockEnabled = preferences.settings.value.appLockEnabled
        val privateTitle = buildString {
            if (!sourceBadge.isNullOrBlank()) {
                append('[').append(sourceBadge.trim()).append("] ")
            }
            append(title.ifBlank { "VIP Alert" })
        }
        val privateBody = body.ifBlank { "Urgent message received" }
        val (publicTitle, publicBody) = publicCopyForVipAlert()
        val id = VIP_BASE_ID + ((conversationId ?: title.hashCode().toLong()).hashCode() and ID_MASK)

        val posted = post(
            notificationId = id,
            channelId = CHANNEL_VIP_ALERTS,
            priority = NotificationCompat.PRIORITY_HIGH,
            appLockEnabled = appLockEnabled,
            privateTitle = privateTitle,
            privateBody = privateBody,
            publicTitle = publicTitle,
            publicBody = publicBody,
            conversationId = conversationId
        )
        if (posted && shouldVibrateDirectly(preferences.settings.value.focusMode)) {
            vibrateForVipAlert()
        }
        return posted
    }

    private fun vibrateForVipAlert() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Vibrator::class.java)
            }
            if (vibrator?.hasVibrator() == true) {
                val effect = VibrationEffect.createWaveform(VIP_VIBRATION_PATTERN, -1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attributes = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_NOTIFICATION)
                        .build()
                    vibrator.vibrate(effect, attributes)
                } else {
                    @Suppress("DEPRECATION")
                    val attributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .build()
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(effect, attributes)
                }
            }
        }
    }

    fun postSnooze(
        conversationId: Long,
        title: String
    ): Boolean {
        val appLockEnabled = preferences.settings.value.appLockEnabled
        val (publicTitle, publicBody) = publicCopyForSnooze()
        val id = SNOOZE_BASE_ID + (conversationId.hashCode() and ID_MASK)

        return post(
            notificationId = id,
            channelId = CHANNEL_SNOOZE,
            priority = NotificationCompat.PRIORITY_DEFAULT,
            appLockEnabled = appLockEnabled,
            privateTitle = title.ifBlank { "Snoozed thread" },
            privateBody = "Snooze expired — ready to review",
            publicTitle = publicTitle,
            publicBody = publicBody,
            conversationId = conversationId
        )
    }

    fun postSitrep(summaryText: String): Boolean {
        val appLockEnabled = preferences.settings.value.appLockEnabled
        val (publicTitle, publicBody) = publicCopyForSitrep()

        return post(
            notificationId = SITREP_ID,
            channelId = CHANNEL_SITREP,
            priority = NotificationCompat.PRIORITY_DEFAULT,
            appLockEnabled = appLockEnabled,
            privateTitle = "Daily SITREP",
            privateBody = summaryText.ifBlank { "Your daily summary is ready" },
            publicTitle = publicTitle,
            publicBody = publicBody,
            conversationId = null
        )
    }

    fun postBackupReminder(): Boolean {
        val spec = buildBackupReminderSpec()

        return post(
            notificationId = spec.notificationId,
            channelId = spec.channelId,
            smallIconRes = spec.smallIconRes,
            priority = spec.priority,
            appLockEnabled = true,
            privateTitle = spec.privateTitle,
            privateBody = spec.privateText,
            publicTitle = spec.publicTitle,
            publicBody = spec.publicText,
            conversationId = null,
            visibilityOverride = spec.visibility,
            forcePublicVersion = true
        )
    }

    private fun post(
        notificationId: Int,
        channelId: String,
        priority: Int,
        appLockEnabled: Boolean,
        privateTitle: String,
        privateBody: String,
        publicTitle: String,
        publicBody: String,
        conversationId: Long?,
        smallIconRes: Int = STATUS_ICON_RES,
        visibilityOverride: Int? = null,
        forcePublicVersion: Boolean = false
    ): Boolean {
        if (!canPostNotifications()) return false
        ensureChannels()

        val contentIntent = launchAppPendingIntent(notificationId, conversationId)
        val redactOnLockscreen = forcePublicVersion || appLockEnabled
        val visibility = visibilityOverride ?: notificationVisibility(appLockEnabled)

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(smallIconRes)
            .setContentTitle(privateTitle)
            .setContentText(privateBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(privateBody))
            .setPriority(priority)
            .setAutoCancel(true)
            .setVisibility(visibility)
            .setContentIntent(contentIntent)

        if (redactOnLockscreen) {
            val publicVersion = NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(smallIconRes)
                .setContentTitle(publicTitle)
                .setContentText(publicBody)
                .setPriority(priority)
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(contentIntent)
                .build()
            builder.setPublicVersion(publicVersion)
        }

        return try {
            notificationManager.notify(notificationId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return notificationManager.areNotificationsEnabled()
    }

    private fun launchAppPendingIntent(requestCode: Int, conversationId: Long?): PendingIntent {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (conversationId != null && conversationId > 0L) {
                putExtra(EXTRA_CONVERSATION_ID, conversationId)
            }
        }
        return PendingIntent.getActivity(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    data class ChannelSpec(
        val id: String,
        val nameResId: Int,
        val importance: Int,
        val description: String,
        val lockscreenVisibility: Int,
        val enableVibration: Boolean = false,
        val vibrationPattern: LongArray? = null,
        val showBadge: Boolean = true,
        val enableSound: Boolean = true
    )

    data class BackupReminderSpec(
        val notificationId: Int,
        val channelId: String,
        val smallIconRes: Int,
        val priority: Int,
        val visibility: Int,
        val privateTitle: String,
        val privateText: String,
        val publicTitle: String,
        val publicText: String
    )

    companion object {
        const val LEGACY_CHANNEL_VIP_ALERTS = "qrf_vip_alerts"
        const val CHANNEL_VIP_ALERTS = "qrf_vip_alerts_v2"
        const val CHANNEL_SNOOZE = "qrf_snooze"
        const val CHANNEL_SITREP = "qrf_sitrep"
        const val CHANNEL_BACKUP_REMINDERS = "qrf_backup_reminders"
        const val CHANNEL_KEEP_ALIVE = "qrf_guard_service"
        const val EXTRA_CONVERSATION_ID = "com.qrf.app.extra.CONVERSATION_ID"

        val STATUS_ICON_RES: Int = R.drawable.ic_qrf_status_compass
        val VIP_VIBRATION_PATTERN: LongArray = longArrayOf(0L, 180L, 90L, 180L, 90L, 320L)

        private const val VIP_BASE_ID = 10_000
        private const val SNOOZE_BASE_ID = 20_000
        private const val SITREP_ID = 40_000
        private const val BACKUP_REMINDER_ID = 50_000
        private const val ID_MASK = 0x1FFF

        fun buildChannelSpecs(): List<ChannelSpec> = listOf(
            ChannelSpec(
                id = CHANNEL_VIP_ALERTS,
                nameResId = R.string.channel_vip_name,
                importance = NotificationManager.IMPORTANCE_HIGH,
                description = "High-priority alerts for VIP messages breaking through Focus Mode",
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE,
                enableVibration = true,
                vibrationPattern = VIP_VIBRATION_PATTERN
            ),
            ChannelSpec(
                id = CHANNEL_SNOOZE,
                nameResId = R.string.channel_snooze_name,
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                description = "Reminders when snoozed conversations resurface",
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            ),
            ChannelSpec(
                id = CHANNEL_SITREP,
                nameResId = R.string.channel_sitrep_name,
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                description = "Once-daily summary of unread messages, deletions, and screened calls",
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            ),
            ChannelSpec(
                id = CHANNEL_BACKUP_REMINDERS,
                nameResId = R.string.channel_backup_reminders_name,
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                description = "Periodic reminders to export an offline encrypted backup before retention pruning",
                lockscreenVisibility = NotificationCompat.VISIBILITY_PRIVATE
            ),
            ChannelSpec(
                id = CHANNEL_KEEP_ALIVE,
                nameResId = R.string.channel_keep_alive_name,
                importance = NotificationManager.IMPORTANCE_MIN,
                description = "Low-priority foreground guard keeping notification capture and call screening responsive",
                lockscreenVisibility = NotificationCompat.VISIBILITY_SECRET,
                enableVibration = false,
                showBadge = false,
                enableSound = false
            )
        )

        fun buildBackupReminderSpec(): BackupReminderSpec {
            val (privateTitle, privateText) = privateCopyForBackupReminder()
            val (publicTitle, publicText) = publicCopyForBackupReminder()
            return BackupReminderSpec(
                notificationId = BACKUP_REMINDER_ID,
                channelId = CHANNEL_BACKUP_REMINDERS,
                smallIconRes = STATUS_ICON_RES,
                priority = NotificationCompat.PRIORITY_DEFAULT,
                visibility = backupReminderVisibility(),
                privateTitle = privateTitle,
                privateText = privateText,
                publicTitle = publicTitle,
                publicText = publicText
            )
        }

        fun shouldVibrateDirectly(focusMode: FocusMode): Boolean = focusMode != FocusMode.ALL

        fun notificationVisibility(appLockEnabled: Boolean): Int =
            if (appLockEnabled) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC

        fun backupReminderVisibility(): Int = NotificationCompat.VISIBILITY_PRIVATE

        fun publicCopyForVipAlert(): Pair<String, String> = "QRF" to "New QRF alert"

        fun publicCopyForSnooze(): Pair<String, String> = "QRF" to "Reminder ready"

        fun publicCopyForSitrep(): Pair<String, String> = "QRF" to "Daily summary ready"

        fun privateCopyForBackupReminder(): Pair<String, String> =
            "Backup recommended" to "Older messages will soon be pruned. Export an encrypted backup in Rules."

        fun publicCopyForBackupReminder(): Pair<String, String> = "QRF" to "Backup reminder"
    }
}
