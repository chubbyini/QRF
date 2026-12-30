package com.qrf.app.data.repo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.qrf.app.data.db.CallDao
import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.domain.calls.CallRuleEntry
import com.qrf.app.domain.calls.CallScreener
import com.qrf.app.domain.calls.CountryCodeResolver
import com.qrf.app.domain.calls.DetectedWhatsAppCall
import com.qrf.app.domain.calls.PhoneNormalizer
import com.qrf.app.domain.calls.ScreenResult
import com.qrf.app.domain.calls.WhatsAppCallScreener
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

data class CallScreeningSnapshot(
    val allowEntries: Set<String> = emptySet(),
    val blockEntries: Map<String, Boolean> = emptyMap(),
    val allowRuleEntries: List<CallRuleEntry> = emptyList(),
    val blockRuleEntries: List<CallRuleEntry> = emptyList()
)

data class CallScreenOutcome(
    val normalizedNumber: String?,
    val rawNumber: String?,
    val contactName: String?,
    val calledAtMs: Long,
    val callMode: CallMode,
    val result: ScreenResult,
    val autoSmsTemplate: String,
    val pendingCallToken: Long?,
    val autoSmsSlotToken: Long?
) {
    val reservedAutoSms: Boolean
        get() = autoSmsSlotToken != null
}

data class WhatsAppCallScreenOutcome(
    val decision: CallDecision,
    val logId: Long,
    val shouldAutoReply: Boolean,
    val replyTemplate: String,
    val resolvedCall: DetectedWhatsAppCall
)

internal interface CallPersistence {
    suspend fun getAllEntries(): List<CallEntryEntity>
    suspend fun insertEntryIgnore(entry: CallEntryEntity): Long
    suspend fun deleteEntryById(id: Long)
    fun observeEntries(): Flow<List<CallEntryEntity>>
    suspend fun insertLog(entry: CallLogEntity): Long
    suspend fun updateLogAutoSmsSent(id: Long, autoSmsSent: Boolean)
    suspend fun getRecentNonBlockedCallTimestamps(normalizedNumber: String, sinceMs: Long): List<Long>
    suspend fun getLastAutoSmsSentAt(normalizedNumber: String): Long?
    fun observeCallLog(): Flow<List<CallLogEntity>>
}

private class RoomCallPersistence(
    private val callDao: CallDao
) : CallPersistence {
    override suspend fun getAllEntries(): List<CallEntryEntity> = callDao.getAllEntries()

    override suspend fun insertEntryIgnore(entry: CallEntryEntity): Long = callDao.insertEntryIgnore(entry)

    override suspend fun deleteEntryById(id: Long) = callDao.deleteEntryById(id)

    override fun observeEntries(): Flow<List<CallEntryEntity>> = callDao.observeEntries()

    override suspend fun insertLog(entry: CallLogEntity): Long = callDao.insertLog(entry)

    override suspend fun updateLogAutoSmsSent(id: Long, autoSmsSent: Boolean) =
        callDao.updateLogAutoSmsSent(id, autoSmsSent)

    override suspend fun getRecentNonBlockedCallTimestamps(
        normalizedNumber: String,
        sinceMs: Long
    ): List<Long> = callDao.getRecentNonBlockedCallTimestamps(normalizedNumber, sinceMs)

    override suspend fun getLastAutoSmsSentAt(normalizedNumber: String): Long? =
        callDao.getLastAutoSmsSentAt(normalizedNumber)

    override fun observeCallLog(): Flow<List<CallLogEntity>> = callDao.observeCallLog()
}

/**
 * Coordinates allow/block entries, fast cached screening lookups, in-flight
 * repeat-caller & Auto-SMS reservations, and call-log persistence.
 */
class CallRepository internal constructor(
    private val persistence: CallPersistence,
    private val preferences: QrfPreferences,
    private val contactLookup: (String) -> String? = { null },
    private val contactNameExists: (String) -> Boolean = { false },
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val simCountryIsoProvider: () -> String? = { null },
    private val networkCountryIsoProvider: () -> String? = { null },
    private val localeCountryIsoProvider: () -> String? = { null }
) {
    constructor(
        callDao: CallDao,
        preferences: QrfPreferences,
        appContext: Context
    ) : this(
        persistence = RoomCallPersistence(callDao),
        preferences = preferences,
        contactLookup = { rawNumber -> lookupContactDisplayName(appContext.applicationContext, rawNumber) },
        contactNameExists = { displayName -> hasContactWithDisplayName(appContext.applicationContext, displayName) },
        simCountryIsoProvider = { readTelephonyCountryIso(appContext.applicationContext, useSim = true) },
        networkCountryIsoProvider = { readTelephonyCountryIso(appContext.applicationContext, useSim = false) },
        localeCountryIsoProvider = { Locale.getDefault().country }
    )

    private data class PendingCall(val token: Long, val timestampMs: Long)
    private data class AutoSmsSlot(val token: Long, val timestampMs: Long)

    @Volatile
    private var cachedSnapshot: CallScreeningSnapshot? = null

    private val snapshotMutex = Mutex()
    private val callStateMutex = Mutex()
    private val tokenGenerator = AtomicLong(0L)
    private val inFlightCalls = HashMap<String, MutableList<PendingCall>>()
    private val inFlightAutoSms = HashMap<String, MutableList<AutoSmsSlot>>()
    private val lastSentAtCache = HashMap<String, Long>()

    fun resolveEffectiveCountryCode(
        configuredOverride: String? = preferences.settings.value.defaultCountryCode
    ): String = CountryCodeResolver.resolveDialCode(
        configuredOverride = configuredOverride,
        simCountryIso = runCatching { simCountryIsoProvider() }.getOrNull(),
        networkCountryIso = runCatching { networkCountryIsoProvider() }.getOrNull(),
        localeCountryIso = runCatching { localeCountryIsoProvider() }.getOrNull()
    )

    fun observeEntries(): Flow<List<CallEntryEntity>> = persistence.observeEntries()

    fun observeCallLog(): Flow<List<CallLogEntity>> = persistence.observeCallLog()

    suspend fun refreshSnapshot(): CallScreeningSnapshot = snapshotMutex.withLock {
        refreshSnapshotLocked()
    }

    private suspend fun refreshSnapshotLocked(): CallScreeningSnapshot {
        val entries = persistence.getAllEntries()
        val defaultCountryCode = resolveEffectiveCountryCode()
        val allow = LinkedHashSet<String>()
        val block = LinkedHashMap<String, Boolean>()
        val allowRules = ArrayList<CallRuleEntry>()
        val blockRules = ArrayList<CallRuleEntry>()
        for (entry in entries) {
            val normalized = PhoneNormalizer.normalize(entry.normalizedNumber, defaultCountryCode) ?: continue
            val ruleEntry = CallRuleEntry(
                normalizedNumber = normalized,
                displayName = entry.displayName,
                rejectInsteadOfSilence = entry.rejectInsteadOfSilence
            )
            when (entry.listType) {
                CallListType.ALLOW -> {
                    allow += normalized
                    allowRules += ruleEntry
                }
                CallListType.BLOCK -> {
                    block[normalized] = (block[normalized] ?: false) || entry.rejectInsteadOfSilence
                    blockRules += ruleEntry
                }
            }
        }
        val snapshot = CallScreeningSnapshot(
            allowEntries = allow,
            blockEntries = block,
            allowRuleEntries = allowRules,
            blockRuleEntries = blockRules
        )
        cachedSnapshot = snapshot
        return snapshot
    }

    suspend fun addEntry(
        rawNumber: String,
        displayName: String,
        listType: CallListType,
        rejectInsteadOfSilence: Boolean = false
    ): Long? {
        val defaultCountryCode = resolveEffectiveCountryCode()
        val normalized = PhoneNormalizer.normalize(rawNumber, defaultCountryCode) ?: return null
        val rowId = snapshotMutex.withLock {
            val inserted = persistence.insertEntryIgnore(
                CallEntryEntity(
                    normalizedNumber = normalized,
                    displayName = displayName.trim().ifBlank { normalized },
                    listType = listType,
                    rejectInsteadOfSilence = rejectInsteadOfSilence,
                    createdAt = clockMs()
                )
            )
            refreshSnapshotLocked()
            inserted
        }
        return if (rowId != -1L) rowId else null
    }

    suspend fun deleteEntry(id: Long) {
        snapshotMutex.withLock {
            persistence.deleteEntryById(id)
            refreshSnapshotLocked()
        }
    }

    suspend fun screenCall(
        rawNumber: String?,
        nowMs: Long = clockMs()
    ): CallScreenOutcome {
        val settings = preferences.settings.value
        val snapshot = cachedSnapshot ?: refreshSnapshot()
        val defaultCountryCode = resolveEffectiveCountryCode(settings.defaultCountryCode)
        val normalized = PhoneNormalizer.normalize(rawNumber, defaultCountryCode)

        // Only pay Contacts IPC on the hot screening path when saved contacts affect the decision.
        // Keep it outside callStateMutex so IPC latency never blocks unrelated concurrent calls.
        val contactName = if (settings.allowAllSavedContacts && !rawNumber.isNullOrBlank() && normalized != null) {
            runCatching { contactLookup(rawNumber) }.getOrNull()
        } else {
            null
        }

        return callStateMutex.withLock {
            val recentTimestamps = if (normalized != null && settings.repeatCallerConfig.enabled) {
                val windowMs = settings.repeatCallerConfig.windowMinutes.coerceAtLeast(1).toLong() * MILLIS_PER_MINUTE
                val dbTimestamps = persistence.getRecentNonBlockedCallTimestamps(normalized, nowMs - windowMs)
                val pendingTimestamps = inFlightCalls[normalized]?.map { it.timestampMs }.orEmpty()
                if (pendingTimestamps.isEmpty()) dbTimestamps else dbTimestamps + pendingTimestamps
            } else {
                emptyList()
            }

            val lastAutoSmsEffective = if (normalized != null && settings.autoSmsConfig.enabled) {
                val dbLast = persistence.getLastAutoSmsSentAt(normalized)
                val cachedLast = lastSentAtCache[normalized]
                val inFlightMax = inFlightAutoSms[normalized]?.maxOfOrNull { it.timestampMs }
                maxTimestamp(maxTimestamp(dbLast, cachedLast), inFlightMax)
            } else {
                null
            }

            val evaluated = CallScreener.evaluate(
                rawNumber = rawNumber,
                nowMs = nowMs,
                mode = settings.callMode,
                allowEntries = snapshot.allowEntries,
                blockEntries = snapshot.blockEntries,
                isSavedContact = contactName != null,
                allowAllSavedContacts = settings.allowAllSavedContacts,
                recentNonBlockedCallTimestampsMs = recentTimestamps,
                lastAutoSmsSentAtMs = lastAutoSmsEffective,
                repeatConfig = settings.repeatCallerConfig,
                autoSmsConfig = settings.autoSmsConfig,
                defaultCountryCode = defaultCountryCode,
                defaultRejectInsteadOfSilence = settings.rejectInsteadOfSilenceDefault
            )

            val isBlocked = normalized != null && normalized in snapshot.blockEntries
            val pendingToken = if (normalized != null && !isBlocked) {
                val token = tokenGenerator.incrementAndGet()
                inFlightCalls.getOrPut(normalized) { mutableListOf() }.add(PendingCall(token, nowMs))
                token
            } else {
                null
            }

            val autoSmsSlotToken = if (evaluated.shouldSendAutoSms && normalized != null) {
                val slotToken = tokenGenerator.incrementAndGet()
                inFlightAutoSms.getOrPut(normalized) { mutableListOf() }.add(AutoSmsSlot(slotToken, nowMs))
                slotToken
            } else {
                null
            }

            CallScreenOutcome(
                normalizedNumber = normalized,
                rawNumber = rawNumber,
                contactName = contactName,
                calledAtMs = nowMs,
                callMode = settings.callMode,
                result = evaluated,
                autoSmsTemplate = settings.autoSmsConfig.template,
                pendingCallToken = pendingToken,
                autoSmsSlotToken = autoSmsSlotToken
            )
        }
    }

    suspend fun recordScreenedCall(outcome: CallScreenOutcome): Long {
        val resolvedName = outcome.contactName ?: if (outcome.normalizedNumber != null && !outcome.rawNumber.isNullOrBlank()) {
            runCatching { contactLookup(outcome.rawNumber) }.getOrNull()
        } else {
            null
        }
        return callStateMutex.withLock {
            try {
                persistence.insertLog(
                    CallLogEntity(
                        normalizedNumber = outcome.normalizedNumber,
                        rawNumber = outcome.rawNumber,
                        contactName = resolvedName,
                        calledAt = outcome.calledAtMs,
                        callMode = outcome.callMode,
                        decision = outcome.result.decision,
                        autoSmsSent = false
                    )
                )
            } finally {
                removePendingCallTokenLocked(outcome.normalizedNumber, outcome.pendingCallToken)
            }
        }
    }

    suspend fun screenAndLogWhatsAppCall(
        call: DetectedWhatsAppCall,
        nowMs: Long = clockMs()
    ): CallDecision = screenAndLogWhatsAppCallWithOutcome(call, nowMs).decision

    suspend fun screenAndLogWhatsAppCallWithOutcome(
        call: DetectedWhatsAppCall,
        nowMs: Long = clockMs()
    ): WhatsAppCallScreenOutcome {
        val settings = preferences.settings.value
        val snapshot = cachedSnapshot ?: refreshSnapshot()
        val defaultCountryCode = resolveEffectiveCountryCode(settings.defaultCountryCode)
        val resolvedCall = call.withDefaultCountryCode(defaultCountryCode)
        val isSavedContact = if (settings.allowAllSavedContacts) {
            if (resolvedCall.normalizedPhone != null) {
                runCatching { contactLookup(resolvedCall.normalizedPhone) != null }.getOrDefault(false)
            } else {
                runCatching { contactNameExists(resolvedCall.callerTitle) }.getOrDefault(false)
            }
        } else {
            false
        }

        val logKey = resolvedCall.normalizedCallLogKey
        val isBlocked = snapshot.blockRuleEntries.any { entry ->
            WhatsAppCallScreener.matchesEntry(resolvedCall, entry, defaultCountryCode)
        }
        return callStateMutex.withLock {
            val recentTimestamps = if (settings.repeatCallerConfig.enabled) {
                val windowMs = settings.repeatCallerConfig.windowMinutes.coerceAtLeast(1).toLong() * MILLIS_PER_MINUTE
                persistence.getRecentNonBlockedCallTimestamps(logKey, nowMs - windowMs)
            } else {
                emptyList()
            }

            val decision = WhatsAppCallScreener.evaluate(
                call = resolvedCall,
                nowMs = nowMs,
                mode = settings.callMode,
                allowEntries = snapshot.allowRuleEntries,
                blockEntries = snapshot.blockRuleEntries,
                isSavedContact = isSavedContact,
                allowAllSavedContacts = settings.allowAllSavedContacts,
                recentNonBlockedCallTimestampsMs = recentTimestamps,
                repeatConfig = settings.repeatCallerConfig,
                declineByDefault = settings.whatsappCallDeclineByDefault,
                defaultCountryCode = defaultCountryCode
            )

            val replyTemplate = settings.autoSmsConfig.template.trim()
            val cooldownMs = settings.autoSmsConfig.cooldownMinutes.coerceAtLeast(0).toLong() * MILLIS_PER_MINUTE
            val lastAutoReplyAt = if (settings.whatsappCallAutoReplyEnabled && !isBlocked) {
                persistence.getLastAutoSmsSentAt(logKey)
            } else {
                null
            }
            val inCooldown = lastAutoReplyAt != null && cooldownMs > 0L && (nowMs - lastAutoReplyAt) < cooldownMs
            val shouldAutoReply = settings.whatsappCallAutoReplyEnabled &&
                (decision == CallDecision.SILENCED || decision == CallDecision.REJECTED) &&
                !isBlocked &&
                replyTemplate.isNotEmpty() &&
                !inCooldown

            val logId = persistence.insertLog(
                CallLogEntity(
                    normalizedNumber = logKey,
                    rawNumber = resolvedCall.sourceBadge,
                    contactName = resolvedCall.callerTitle,
                    calledAt = nowMs,
                    callMode = settings.callMode,
                    decision = decision,
                    autoSmsSent = false
                )
            )
            WhatsAppCallScreenOutcome(
                decision = decision,
                logId = logId,
                shouldAutoReply = shouldAutoReply,
                replyTemplate = replyTemplate,
                resolvedCall = resolvedCall
            )
        }
    }

    suspend fun markWhatsAppAutoReplySent(logId: Long) {
        if (logId <= 0L) return
        callStateMutex.withLock {
            persistence.updateLogAutoSmsSent(logId, true)
        }
    }

    suspend fun recordFailOpenCall(
        rawNumber: String?,
        calledAtMs: Long = clockMs()
    ): Long {
        val normalized = PhoneNormalizer.normalize(rawNumber, resolveEffectiveCountryCode())
        val contactName = if (normalized != null && !rawNumber.isNullOrBlank()) {
            runCatching { contactLookup(rawNumber) }.getOrNull()
        } else {
            null
        }
        return persistence.insertLog(
            CallLogEntity(
                normalizedNumber = normalized,
                rawNumber = rawNumber,
                contactName = contactName,
                calledAt = calledAtMs,
                callMode = preferences.settings.value.callMode,
                decision = CallDecision.FAIL_OPEN,
                autoSmsSent = false
            )
        )
    }

    suspend fun completeAutoSmsAttempt(
        logId: Long,
        normalizedNumber: String,
        reservedAtMs: Long,
        slotToken: Long,
        sent: Boolean
    ) {
        callStateMutex.withLock {
            try {
                if (sent) {
                    lastSentAtCache[normalizedNumber] = maxTimestamp(lastSentAtCache[normalizedNumber], reservedAtMs) ?: reservedAtMs
                    if (logId > 0L) {
                        persistence.updateLogAutoSmsSent(logId, true)
                    }
                }
            } finally {
                removeAutoSmsSlotLocked(normalizedNumber, slotToken)
            }
        }
    }

    suspend fun releaseReservations(outcome: CallScreenOutcome) {
        callStateMutex.withLock {
            removePendingCallTokenLocked(outcome.normalizedNumber, outcome.pendingCallToken)
            removeAutoSmsSlotLocked(outcome.normalizedNumber, outcome.autoSmsSlotToken)
        }
    }

    private fun removePendingCallTokenLocked(normalizedNumber: String?, token: Long?) {
        if (normalizedNumber == null || token == null) return
        val list = inFlightCalls[normalizedNumber] ?: return
        list.removeAll { it.token == token }
        if (list.isEmpty()) {
            inFlightCalls.remove(normalizedNumber)
        }
    }

    private fun removeAutoSmsSlotLocked(normalizedNumber: String?, token: Long?) {
        if (normalizedNumber == null || token == null) return
        val list = inFlightAutoSms[normalizedNumber] ?: return
        list.removeAll { it.token == token }
        if (list.isEmpty()) {
            inFlightAutoSms.remove(normalizedNumber)
        }
    }

    private fun maxTimestamp(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }

    companion object {
        private const val MILLIS_PER_MINUTE = 60_000L

        internal fun readTelephonyCountryIso(context: Context, useSim: Boolean): String? = runCatching {
            val tm = context.getSystemService(TelephonyManager::class.java) ?: return@runCatching null
            val iso = if (useSim) tm.simCountryIso else tm.networkCountryIso
            iso?.takeIf { it.isNotBlank() }
        }.getOrNull()

        internal fun lookupContactDisplayName(context: Context, rawNumber: String): String? {
            if (rawNumber.isBlank()) return null
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return null

            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(rawNumber)
            )
            val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
            return context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }

        internal fun hasContactWithDisplayName(context: Context, displayName: String): Boolean {
            val cleaned = displayName.trim()
            if (cleaned.isEmpty()) return false
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return false

            val projection = arrayOf(ContactsContract.Contacts._ID)
            val selection = "LOWER(${ContactsContract.Contacts.DISPLAY_NAME}) = ?"
            val args = arrayOf(cleaned.lowercase(Locale.ROOT))
            return context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        }
    }
}
