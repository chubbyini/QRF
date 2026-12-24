package com.qrf.app.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import com.qrf.app.QrfApplication
import com.qrf.app.R
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed interface WidgetState {
    data object MarkOnly : WidgetState
    data class UnlockedCounts(
        val urgentUnread: Int,
        val workUnread: Int,
        val noiseUnread: Int
    ) : WidgetState

    companion object {
        fun fromLock(
            appLockEnabled: Boolean,
            urgentUnread: Int = 0,
            workUnread: Int = 0,
            noiseUnread: Int = 0
        ): WidgetState = if (appLockEnabled) {
            MarkOnly
        } else {
            UnlockedCounts(
                urgentUnread = urgentUnread.coerceAtLeast(0),
                workUnread = workUnread.coerceAtLeast(0),
                noiseUnread = noiseUnread.coerceAtLeast(0)
            )
        }
    }
}

/**
 * Native RemoteViews home-screen widget displaying the Sojourner Builds waymark.
 * When App Lock is ON, strictly renders ONLY the waymark icon with zero counts or text.
 */
class SojournerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val app = context.applicationContext as? QrfApplication
        if (app == null || app.container.preferences.settings.value.appLockEnabled) {
            updateWidgets(context, appWidgetManager, appWidgetIds, WidgetState.MarkOnly)
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val conversations = app.container.messageRepository.observeConversations().first()
                var urgent = 0
                var work = 0
                var noise = 0
                for (summary in conversations) {
                    val unread = summary.conversation.unreadCount
                    if (unread <= 0) continue
                    when (summary.conversation.lane) {
                        Lane.URGENT -> urgent += unread
                        Lane.WORK -> work += unread
                        Lane.NOISE -> noise += unread
                        Lane.DEFAULT -> Unit
                    }
                }
                val state = WidgetState.fromLock(
                    appLockEnabled = app.container.preferences.settings.value.appLockEnabled,
                    urgentUnread = urgent,
                    workUnread = work,
                    noiseUnread = noise
                )
                updateWidgets(context, appWidgetManager, appWidgetIds, state)
            } catch (_: Throwable) {
                updateWidgets(context, appWidgetManager, appWidgetIds, WidgetState.MarkOnly)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        fun refreshAll(context: Context) {
            val appContext = context.applicationContext
            val manager = AppWidgetManager.getInstance(appContext)
            val ids = manager.getAppWidgetIds(ComponentName(appContext, SojournerWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val intent = Intent(appContext, SojournerWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            }
            appContext.sendBroadcast(intent)
        }

        private fun updateWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            state: WidgetState
        ) {
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            for (widgetId in appWidgetIds) {
                val views = RemoteViews(context.packageName, R.layout.widget_sojourner)
                views.setOnClickPendingIntent(R.id.widget_root, pendingIntent)
                views.setImageViewResource(R.id.widget_waymark, R.drawable.ic_sojourner_waymark)

                when (state) {
                    WidgetState.MarkOnly -> {
                        views.setViewVisibility(R.id.widget_counts_container, View.GONE)
                        views.setTextViewText(R.id.widget_urgent_count, "")
                        views.setTextViewText(R.id.widget_work_count, "")
                        views.setTextViewText(R.id.widget_noise_count, "")
                    }
                    is WidgetState.UnlockedCounts -> {
                        views.setViewVisibility(R.id.widget_counts_container, View.VISIBLE)
                        views.setTextViewText(R.id.widget_urgent_count, "U ${state.urgentUnread}")
                        views.setTextViewText(R.id.widget_work_count, "W ${state.workUnread}")
                        views.setTextViewText(R.id.widget_noise_count, "N ${state.noiseUnread}")
                    }
                }
                appWidgetManager.updateAppWidget(widgetId, views)
            }
        }
    }
}
