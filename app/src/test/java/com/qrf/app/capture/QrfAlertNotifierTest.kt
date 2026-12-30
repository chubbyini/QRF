package com.qrf.app.capture

import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import com.qrf.app.R
import com.qrf.app.domain.model.FocusMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrfAlertNotifierTest {

    @Test
    fun `vip channel spec uses versioned id, high importance, and tactical vibration pattern`() {
        val specs = QrfAlertNotifier.buildChannelSpecs()
        val vipSpec = specs.firstOrNull { it.id == QrfAlertNotifier.CHANNEL_VIP_ALERTS }
        assertNotNull(vipSpec)
        requireNotNull(vipSpec)
        assertEquals("qrf_vip_alerts_v2", vipSpec.id)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, vipSpec.importance)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, vipSpec.lockscreenVisibility)
        assertTrue(vipSpec.enableVibration)
        assertArrayEquals(
            longArrayOf(0L, 180L, 90L, 180L, 90L, 320L),
            vipSpec.vibrationPattern
        )
        assertArrayEquals(QrfAlertNotifier.VIP_VIBRATION_PATTERN, vipSpec.vibrationPattern)
    }

    @Test
    fun `backup reminders channel spec uses private lockscreen visibility`() {
        val specs = QrfAlertNotifier.buildChannelSpecs()
        val backupSpec = specs.firstOrNull { it.id == QrfAlertNotifier.CHANNEL_BACKUP_REMINDERS }
        assertNotNull(backupSpec)
        requireNotNull(backupSpec)
        assertEquals("qrf_backup_reminders", backupSpec.id)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, backupSpec.lockscreenVisibility)
    }

    @Test
    fun `backup reminder spec uses status compass icon, private visibility, and lockscreen-safe public copy`() {
        val spec = QrfAlertNotifier.buildBackupReminderSpec()
        assertEquals(QrfAlertNotifier.CHANNEL_BACKUP_REMINDERS, spec.channelId)
        assertEquals(R.drawable.ic_qrf_status_compass, spec.smallIconRes)
        assertEquals(QrfAlertNotifier.STATUS_ICON_RES, spec.smallIconRes)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, spec.visibility)
        assertEquals("QRF", spec.publicTitle)
        assertFalse(spec.publicTitle.any { it.isDigit() })
        assertFalse(spec.publicText.contains("message", ignoreCase = true))
        assertFalse(spec.publicText.any { it.isDigit() })
    }

    @Test
    fun `keep alive channel spec uses guard id, min importance, secret visibility, and no vibration`() {
        val specs = QrfAlertNotifier.buildChannelSpecs()
        val keepAliveSpec = specs.firstOrNull { it.id == QrfAlertNotifier.CHANNEL_KEEP_ALIVE }
        assertNotNull(keepAliveSpec)
        requireNotNull(keepAliveSpec)
        assertEquals("qrf_guard_service", keepAliveSpec.id)
        assertEquals(NotificationManager.IMPORTANCE_MIN, keepAliveSpec.importance)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, keepAliveSpec.lockscreenVisibility)
        assertFalse(keepAliveSpec.enableVibration)
        assertFalse(keepAliveSpec.enableSound)
        assertFalse(keepAliveSpec.showBadge)
    }

    @Test
    fun `shouldVibrateDirectly returns false for ALL and true for restricted focus modes`() {
        assertFalse(QrfAlertNotifier.shouldVibrateDirectly(FocusMode.ALL))
        assertTrue(QrfAlertNotifier.shouldVibrateDirectly(FocusMode.WORK_ONLY))
        assertTrue(QrfAlertNotifier.shouldVibrateDirectly(FocusMode.URGENT_ONLY))
        assertTrue(QrfAlertNotifier.shouldVibrateDirectly(FocusMode.SILENT))
    }
}
