package com.qrf.app.capture

import androidx.core.app.NotificationCompat
import com.qrf.app.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QrfAlertNotifierTest {

    @Test
    fun `vip channel uses expected tactical vibration pattern`() {
        assertEquals("qrf_vip_alerts", QrfAlertNotifier.CHANNEL_VIP_ALERTS)
        assertArrayEquals(
            longArrayOf(0L, 180L, 90L, 180L, 90L, 320L),
            QrfAlertNotifier.VIP_VIBRATION_PATTERN
        )
    }

    @Test
    fun `small icon uses 24dp monochrome status compass`() {
        assertEquals(R.drawable.ic_qrf_status_compass, QrfAlertNotifier.STATUS_ICON_RES)
    }

    @Test
    fun `backup reminder uses private visibility and lockscreen-safe public copy`() {
        assertEquals("qrf_backup_reminders", QrfAlertNotifier.CHANNEL_BACKUP_REMINDERS)
        assertEquals(
            NotificationCompat.VISIBILITY_PRIVATE,
            QrfAlertNotifier.backupReminderVisibility()
        )
        val (publicTitle, publicBody) = QrfAlertNotifier.publicCopyForBackupReminder()
        assertEquals("QRF", publicTitle)
        assertFalse(publicBody.contains("message", ignoreCase = true))
        assertFalse(publicBody.any { it.isDigit() })
    }
}
