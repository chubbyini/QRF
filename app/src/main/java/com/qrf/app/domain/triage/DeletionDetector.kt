package com.qrf.app.domain.triage

import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.ParsedMessage
import java.util.Locale

data class ActiveMessageSnapshot(
    val fingerprint: String,
    val sender: String,
    val text: String,
    val sentAt: Long
)

/**
 * Pure-Kotlin deletion and retraction detector.
 *
 * Detects sender deletions via:
 * 1. Replacement notifications carrying deletion placeholders (`isDeletionMarker == true`).
 * 2. Reposted `MessagingStyle` bundles (`input.messages` non-empty) that drop a previously
 *    captured message within the active bundle time span while keeping other bundle messages.
 *
 * User swipe-aways, in-app reads, and QRF's own Dismiss Originals cancellations never
 * trigger deletion.
 */
object DeletionDetector {
    const val REASON_CLICK = 1
    const val REASON_CANCEL = 2
    const val REASON_CANCEL_ALL = 3
    const val REASON_APP_CANCEL = 8
    const val REASON_APP_CANCEL_ALL = 9
    const val REASON_LISTENER_CANCEL = 10
    const val REASON_LISTENER_CANCEL_ALL = 11
    const val REASON_GROUP_SUMMARY_CANCELED = 12
    const val REASON_GROUP_OPTIMIZATION = 13
    const val REASON_SNOOZED = 18
    const val REASON_TIMEOUT = 19
    const val REASON_ASSISTANT_CANCEL = 22

    private val IGNORED_REMOVAL_REASONS = setOf(
        REASON_CLICK,
        REASON_CANCEL,
        REASON_CANCEL_ALL,
        REASON_APP_CANCEL,
        REASON_APP_CANCEL_ALL,
        REASON_LISTENER_CANCEL,
        REASON_LISTENER_CANCEL_ALL,
        REASON_GROUP_SUMMARY_CANCELED,
        REASON_GROUP_OPTIMIZATION,
        REASON_SNOOZED,
        REASON_TIMEOUT,
        REASON_ASSISTANT_CANCEL
    )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private const val TIMESTAMP_SKEW_MS = 5_000L

    fun shouldIgnoreRemovalReason(reason: Int): Boolean = reason in IGNORED_REMOVAL_REASONS

    fun detectRetractedFingerprints(
        input: NotificationInput,
        parsed: List<ParsedMessage>,
        activeThreadMessages: List<ActiveMessageSnapshot>,
        previousBundleFingerprints: Set<String> = emptySet()
    ): List<String> {
        if (input.isGroupSummary || parsed.isEmpty() || activeThreadMessages.isEmpty()) {
            return emptyList()
        }

        val (deletionPlaceholders, nonDeletionParsed) = parsed.partition { it.isDeletionMarker }

        val retainedFingerprints = LinkedHashSet<String>()
        for (active in activeThreadMessages) {
            if (nonDeletionParsed.any { matchesActiveMessage(active, it) }) {
                retainedFingerprints += active.fingerprint
            }
        }

        val retractedFingerprints = LinkedHashSet<String>()

        for (placeholder in deletionPlaceholders) {
            val normalizedPlaceholderSender = normalizeSender(placeholder.sender)
            val eligible = activeThreadMessages
                .asSequence()
                .filter { it.fingerprint !in retainedFingerprints }
                .filter { it.fingerprint !in retractedFingerprints }
                .filter { it.sentAt <= placeholder.sentAt + TIMESTAMP_SKEW_MS }

            val senderMatch = eligible
                .filter {
                    normalizedPlaceholderSender.isEmpty() ||
                        normalizeSender(it.sender) == normalizedPlaceholderSender
                }
                .maxByOrNull { it.sentAt }

            val candidate = senderMatch ?: if (
                normalizedPlaceholderSender == normalizeSender(placeholder.threadTitle)
            ) {
                eligible.maxByOrNull { it.sentAt }
            } else {
                null
            }

            if (candidate != null) {
                retractedFingerprints += candidate.fingerprint
            }
        }

        if (input.messages.isNotEmpty() &&
            nonDeletionParsed.isNotEmpty() &&
            retainedFingerprints.isNotEmpty()
        ) {
            val minBundleSentAt = nonDeletionParsed.minOf { it.sentAt }
            for (active in activeThreadMessages) {
                if (active.fingerprint !in retainedFingerprints &&
                    active.fingerprint !in retractedFingerprints &&
                    active.sentAt >= minBundleSentAt
                ) {
                    retractedFingerprints += active.fingerprint
                }
            }
            if (previousBundleFingerprints.isNotEmpty() &&
                retainedFingerprints.size < previousBundleFingerprints.size &&
                previousBundleFingerprints.any { it in retainedFingerprints } &&
                nonDeletionParsed.size < previousBundleFingerprints.size &&
                nonDeletionParsed.all { p -> activeThreadMessages.any { matchesActiveMessage(it, p) } }
            ) {
                val activeFingerprints = activeThreadMessages.mapTo(HashSet()) { it.fingerprint }
                for (prevFp in previousBundleFingerprints) {
                    if (prevFp in activeFingerprints &&
                        prevFp !in retainedFingerprints &&
                        prevFp !in retractedFingerprints
                    ) {
                        retractedFingerprints += prevFp
                    }
                }
            }
        }

        return retractedFingerprints.toList()
    }

    private fun matchesActiveMessage(active: ActiveMessageSnapshot, parsed: ParsedMessage): Boolean {
        if (normalizeSender(active.sender) != normalizeSender(parsed.sender)) return false
        if (normalizeText(active.text) != normalizeText(parsed.text)) return false
        return active.sentAt == parsed.sentAt || (active.sentAt / 1000L) == (parsed.sentAt / 1000L)
    }

    private fun normalizeSender(sender: String): String =
        sender.trim().lowercase(Locale.ROOT)

    private fun normalizeText(text: String): String =
        text.trim().replace(WHITESPACE_REGEX, " ")
}
