package com.qrf.app.domain.model

enum class Lane {
    URGENT,
    WORK,
    NOISE,
    DEFAULT
}

enum class FocusMode {
    ALL,
    WORK_ONLY,
    URGENT_ONLY,
    SILENT
}

enum class MatchType {
    APP_SOURCE,
    SENDER_OR_TITLE,
    KEYWORD
}

/**
 * User-defined matcher that routes incoming Messages and Conversations into a Lane.
 */
data class TriageRule(
    val id: Long,
    val lane: Lane,
    val matchType: MatchType,
    val pattern: String,
    val isVip: Boolean,
    val enabled: Boolean,
    val priority: Int
)
