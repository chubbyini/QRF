package com.qrf.app.domain.backup

/**
 * Pure-Kotlin policy deciding when to remind the user to export an offline encrypted backup
 * before daily retention pruning removes their oldest stored messages.
 */
object BackupReminderPolicy {
    const val REMINDER_LEAD_DAYS = 3L
    const val COOLDOWN_DAYS = 7L
    private const val DAY_MS = 24L * 60L * 60L * 1_000L

    fun shouldRemind(
        nowMs: Long,
        retentionDays: Int,
        oldestMessageAtMs: Long?,
        lastBackupExportAtMs: Long,
        lastBackupReminderAtMs: Long
    ): Boolean {
        if (oldestMessageAtMs == null) return false

        val safeRetentionDays = retentionDays.coerceAtLeast(1).toLong()
        val pruneAtMs = oldestMessageAtMs + safeRetentionDays * DAY_MS
        val approachingPrune = nowMs + REMINDER_LEAD_DAYS * DAY_MS >= pruneAtMs
        if (!approachingPrune) return false

        val cooldownMs = COOLDOWN_DAYS * DAY_MS
        val noRecentExport = lastBackupExportAtMs <= 0L || (nowMs - lastBackupExportAtMs) >= cooldownMs
        val noRecentReminder = lastBackupReminderAtMs <= 0L || (nowMs - lastBackupReminderAtMs) >= cooldownMs
        return noRecentExport && noRecentReminder
    }
}
