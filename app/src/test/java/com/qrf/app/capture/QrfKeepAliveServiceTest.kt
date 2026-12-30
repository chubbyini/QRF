package com.qrf.app.capture

import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import com.qrf.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrfKeepAliveServiceTest {

    @Test
    fun `buildKeepAliveSpec uses guard channel, secret visibility, ongoing flag, and compass icon`() {
        val spec = QrfKeepAliveService.buildKeepAliveSpec()
        assertEquals(QrfAlertNotifier.CHANNEL_KEEP_ALIVE, spec.channelId)
        assertEquals(R.drawable.ic_qrf_status_compass, spec.smallIconRes)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, spec.visibility)
        assertTrue(spec.ongoing)
        assertEquals("QRF Active", spec.title)
        assertTrue(spec.text.isNotBlank())
    }

    @Test
    fun `foregroundServiceTypeForSdk uses specialUse on API 34+ and 0 on API 29-33`() {
        assertEquals(0, QrfKeepAliveService.foregroundServiceTypeForSdk(Build.VERSION_CODES.Q))
        assertEquals(0, QrfKeepAliveService.foregroundServiceTypeForSdk(Build.VERSION_CODES.TIRAMISU))
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            QrfKeepAliveService.foregroundServiceTypeForSdk(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            QrfKeepAliveService.foregroundServiceTypeForSdk(35)
        )
    }

    @Test
    fun `shouldRunKeepAlive requires enabled preference and at least one active guard role or listener`() {
        assertTrue(QrfKeepAliveService.shouldRunKeepAlive(enabled = true, listenerEnabled = true, callScreeningHeld = false))
        assertTrue(QrfKeepAliveService.shouldRunKeepAlive(enabled = true, listenerEnabled = false, callScreeningHeld = true))
        assertTrue(QrfKeepAliveService.shouldRunKeepAlive(enabled = true, listenerEnabled = true, callScreeningHeld = true))

        assertFalse(QrfKeepAliveService.shouldRunKeepAlive(enabled = false, listenerEnabled = true, callScreeningHeld = true))
        assertFalse(QrfKeepAliveService.shouldRunKeepAlive(enabled = true, listenerEnabled = false, callScreeningHeld = false))
        assertFalse(QrfKeepAliveService.shouldRunKeepAlive(enabled = false, listenerEnabled = false, callScreeningHeld = false))
    }
}
