package com.qrf.app.domain.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupReminderPolicyTest {

    private val dayMs = 24L * 60L * 60L * 1_000L

    @Test
    fun `returns false when there are no stored messages`() {
        assertFalse(
            BackupReminderPolicy.shouldRemind(
                nowMs = 100L * dayMs,
                retentionDays = 30,
                oldestMessageAtMs = null,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns false when oldest message is more than 3 days away from pruning`() {
        val nowMs = 100L * dayMs
        // retentionDays = 30, oldest is 26 days old -> 4 days left before prune
        val oldestAtMs = nowMs - 26L * dayMs
        assertFalse(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns true when oldest message will be pruned within 3 days and no recent export or reminder`() {
        val nowMs = 100L * dayMs
        // Exactly 3 days left before prune: oldest is 27 days old with 30-day retention
        val oldestAtMs = nowMs - 27L * dayMs
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns false when backup was exported within last 7 days`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 28L * dayMs
        assertFalse(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = nowMs - (7L * dayMs - 1L),
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns true when last backup export was 7 days ago or more`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 28L * dayMs
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = nowMs - 7L * dayMs,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns false when backup reminder was posted within last 7 days`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 29L * dayMs
        assertFalse(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = nowMs - (7L * dayMs - 1L)
            )
        )
    }

    @Test
    fun `returns true when last backup reminder was 7 days ago or more`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 29L * dayMs
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = nowMs - 7L * dayMs
            )
        )
    }

    @Test
    fun `coerces non-positive retentionDays to 1 day`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 1L * dayMs
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 0,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = -5,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns true when nowMs is already past pruneAtMs and no recent export or reminder`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 40L * dayMs
        assertTrue(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = 0L,
                lastBackupReminderAtMs = 0L
            )
        )
    }

    @Test
    fun `returns false when both export and reminder cooldowns are active`() {
        val nowMs = 100L * dayMs
        val oldestAtMs = nowMs - 29L * dayMs
        assertFalse(
            BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = 30,
                oldestMessageAtMs = oldestAtMs,
                lastBackupExportAtMs = nowMs - 2L * dayMs,
                lastBackupReminderAtMs = nowMs - 1L * dayMs
            )
        )
    }
}
