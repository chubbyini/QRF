package com.qrf.app.capture

import com.qrf.app.domain.triage.DeletionDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QrfNotificationListenerServiceTest {

    @Test
    fun `handleNotificationRemoved ignores user swipe-away, app cancel, and listener cancel reasons`() {
        assertEquals(2, DeletionDetector.REASON_CANCEL)
        assertEquals(3, DeletionDetector.REASON_CANCEL_ALL)
        assertEquals(8, DeletionDetector.REASON_APP_CANCEL)
        assertEquals(10, DeletionDetector.REASON_LISTENER_CANCEL)

        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_CANCEL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_CANCEL_ALL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_APP_CANCEL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_LISTENER_CANCEL))
        assertFalse(QrfNotificationListenerService.handleNotificationRemoved(999))
    }
}
