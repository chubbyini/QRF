package com.qrf.app.capture

import android.app.Notification
import android.content.Context
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

class SpikeNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val notification = sbn.notification ?: return
        val extras = notification.extras
        val packageName = sbn.packageName.orEmpty()
        val userManager = getSystemService(Context.USER_SERVICE) as? UserManager
        val userHandleSerial = try {
            userManager?.getSerialNumberForUser(sbn.user) ?: -1L
        } catch (_: Throwable) {
            -1L
        }
        val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val hasRemoteInput = notification.actions
            ?.any { !it.remoteInputs.isNullOrEmpty() } == true
        val messageBundleCount = extras?.getParcelableArray(Notification.EXTRA_MESSAGES)?.size ?: 0
        val remoteInputKeys = notification.actions
            ?.flatMap { action -> action.remoteInputs?.mapNotNull { it.resultKey }.orEmpty() }
            .orEmpty()

        Log.i(
            TAG,
            "POST packageName=$packageName userHandleSerial=$userHandleSerial " +
                "isGroupSummary=$isGroupSummary title=$title text=$text " +
                "hasRemoteInput=$hasRemoteInput remoteInputKeys=$remoteInputKeys " +
                "messagesCount=$messageBundleCount key=${sbn.key}"
        )
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        sbn ?: return
        val packageName = sbn.packageName.orEmpty()
        val userManager = getSystemService(Context.USER_SERVICE) as? UserManager
        val userHandleSerial = try {
            userManager?.getSerialNumberForUser(sbn.user) ?: -1L
        } catch (_: Throwable) {
            -1L
        }
        Log.i(
            TAG,
            "REMOVE packageName=$packageName userHandleSerial=$userHandleSerial " +
                "reason=$reason key=${sbn.key}"
        )
    }

    companion object {
        const val TAG = "QrfSpike"
    }
}
