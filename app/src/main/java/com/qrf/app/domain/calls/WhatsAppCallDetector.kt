package com.qrf.app.domain.calls

import java.util.Locale

data class WhatsAppCallInput(
    val packageName: String,
    val profileId: Int,
    val category: String?,
    val title: String?,
    val text: String?,
    val subText: String? = null,
    val conversationTitle: String? = null,
    val actionLabels: List<String> = emptyList(),
    val isGroupSummary: Boolean = false,
    val channelId: String? = null
)

data class DetectedWhatsAppCall(
    val packageName: String,
    val profileId: Int,
    val sourceBadge: String,
    val callerTitle: String,
    val normalizedPhone: String?,
    val callerKey: String,
    val isVideoCall: Boolean,
    val declineActionIndex: Int?
) {
    val normalizedCallLogKey: String
        get() = "wa:$profileId:$callerKey"

    /**
     * Re-normalizes [callerTitle] using [defaultCountryCode] without re-running
     * notification-level detection.
     */
    fun withDefaultCountryCode(defaultCountryCode: String): DetectedWhatsAppCall {
        val renormalizedPhone = PhoneNormalizer.normalize(callerTitle, defaultCountryCode)
        val updatedKey = renormalizedPhone ?: WhatsAppCallDetector.normalizeDisplayName(callerTitle)
        return copy(
            normalizedPhone = renormalizedPhone,
            callerKey = updatedKey
        )
    }
}

/**
 * Pure-Kotlin detector for incoming WhatsApp, Dual WhatsApp, and WhatsApp Business
 * call notifications. Keeps `domain/calls` free of `android.*` imports.
 */
object WhatsAppCallDetector {
    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    private val SUPPORTED_PACKAGES = setOf(PKG_WHATSAPP, PKG_WHATSAPP_BUSINESS)
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val DECLINE_ACTION_KEYWORDS = setOf("decline", "reject", "dismiss")
    private val ANSWER_ACTION_KEYWORDS = setOf("answer", "accept")
    private val ONGOING_ACTION_KEYWORDS = setOf("hang up", "end call")
    private val MESSAGE_ACTION_KEYWORDS = setOf("reply", "mark as read")

    private val ONGOING_COPY_MARKERS = listOf(
        "ongoing voice call",
        "ongoing video call",
        "ongoing call",
        "voice call in progress",
        "video call in progress",
        "tap to return to call",
        "returning to call"
    )

    private val IGNORED_COPY_MARKERS = ONGOING_COPY_MARKERS + listOf(
        "missed voice call",
        "missed video call",
        "missed call",
        "missed group",
        "call ended",
        "call declined"
    )

    private val INCOMING_COPY_MARKERS = listOf(
        "incoming voice call",
        "incoming video call",
        "incoming group voice call",
        "incoming group video call",
        "incoming group call",
        "incoming call",
        "whatsapp business call",
        "whatsapp call"
    )

    fun isSupportedPackage(packageName: String): Boolean = packageName in SUPPORTED_PACKAGES

    fun sourceBadge(packageName: String, profileId: Int): String = when (packageName) {
        PKG_WHATSAPP -> if (profileId == 0) "WA" else "WA Dual"
        PKG_WHATSAPP_BUSINESS -> if (profileId == 0) "WA Biz" else "WA Biz Dual"
        else -> packageName
    }

    fun isOngoingCall(input: WhatsAppCallInput): Boolean {
        if (input.packageName !in SUPPORTED_PACKAGES) return false
        val normalizedActions = input.actionLabels.map { it.trim().lowercase(Locale.ROOT) }
        if (isLikelyChatMessage(input, normalizedActions)) return false

        val isCallCategory = input.category?.trim()?.lowercase(Locale.ROOT) == "call"
        val normalizedChannelId = input.channelId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isVoipChannel = normalizedChannelId.startsWith("voip_notification") ||
            normalizedChannelId.startsWith("voip_voice_chat_notification")
        val bodyCopy = bodyCopyLowercase(input)
        val hasOngoingCopy = ONGOING_COPY_MARKERS.any { bodyCopy.contains(it) }
        val hasAnswerAction = normalizedActions.any { matchesActionKeyword(it, ANSWER_ACTION_KEYWORDS) }
        val hasOngoingAction = normalizedActions.any { matchesActionKeyword(it, ONGOING_ACTION_KEYWORDS) }
        val isOngoing = hasOngoingCopy || (hasOngoingAction && !hasAnswerAction)

        if (input.isGroupSummary && !(isCallCategory || isVoipChannel || isOngoing)) {
            return false
        }
        return isOngoing
    }

    fun detect(
        input: WhatsAppCallInput,
        defaultCountryCode: String = "+234"
    ): DetectedWhatsAppCall? {
        if (input.packageName !in SUPPORTED_PACKAGES) return null

        val normalizedActions = input.actionLabels.map { it.trim().lowercase(Locale.ROOT) }
        if (isLikelyChatMessage(input, normalizedActions)) return null

        val bodyCopy = bodyCopyLowercase(input)

        if (IGNORED_COPY_MARKERS.any { bodyCopy.contains(it) }) return null
        val declineIndex = normalizedActions.indexOfFirst { label ->
            matchesActionKeyword(label, DECLINE_ACTION_KEYWORDS)
        }.takeIf { it >= 0 }
        val hasDeclineAction = declineIndex != null
        val hasAnswerAction = normalizedActions.any { label ->
            matchesActionKeyword(label, ANSWER_ACTION_KEYWORDS)
        }
        val hasOngoingAction = normalizedActions.any { label ->
            matchesActionKeyword(label, ONGOING_ACTION_KEYWORDS)
        }

        if (hasOngoingAction && !hasAnswerAction) return null

        val isCallCategory = input.category?.trim()?.lowercase(Locale.ROOT) == "call"
        val normalizedChannelId = input.channelId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isVoipChannel = normalizedChannelId.startsWith("voip_notification") ||
            normalizedChannelId.startsWith("voip_voice_chat_notification")
        if (input.isGroupSummary && !(isCallCategory || isVoipChannel || (hasDeclineAction && hasAnswerAction))) {
            return null
        }

        val hasIncomingCopy = INCOMING_COPY_MARKERS.any { bodyCopy.contains(it) }
        val isIncoming = isCallCategory || isVoipChannel || (hasDeclineAction && hasAnswerAction) || hasIncomingCopy
        if (!isIncoming) return null

        val callerTitle = input.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.conversationTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Unknown caller"
        val normalizedPhone = PhoneNormalizer.normalize(callerTitle, defaultCountryCode)
        val callerKey = normalizedPhone ?: normalizeDisplayName(callerTitle)

        return DetectedWhatsAppCall(
            packageName = input.packageName,
            profileId = input.profileId,
            sourceBadge = sourceBadge(input.packageName, input.profileId),
            callerTitle = callerTitle,
            normalizedPhone = normalizedPhone,
            callerKey = callerKey,
            isVideoCall = bodyCopy.contains("video"),
            declineActionIndex = declineIndex
        )
    }

    internal fun normalizeDisplayName(raw: String): String =
        raw.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)

    private fun isLikelyChatMessage(
        input: WhatsAppCallInput,
        normalizedActions: List<String>
    ): Boolean {
        if (input.category?.trim().equals("msg", ignoreCase = true)) return true
        if (normalizedActions.any { matchesActionKeyword(it, MESSAGE_ACTION_KEYWORDS) }) return true
        val normalizedChannelId = input.channelId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return normalizedChannelId.startsWith("individual_chat_") ||
            normalizedChannelId.startsWith("group_chat_")
    }

    private fun bodyCopyLowercase(input: WhatsAppCallInput): String = buildString {
        input.text?.let { append(it).append(' ') }
        input.subText?.let { append(it) }
    }.trim().lowercase(Locale.ROOT)

    private fun matchesActionKeyword(label: String, keywords: Set<String>): Boolean {
        if (label.isEmpty()) return false
        return keywords.any { kw -> label == kw || label.startsWith("$kw ") }
    }
}
