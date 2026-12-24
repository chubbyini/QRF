package com.qrf.app.domain.model

/**
 * Active cellular call screening policy.
 */
enum class CallMode {
    ALLOW_LIST_ONLY,
    BLOCK_LIST,
    SILENCE_ALL
}

enum class CallListType {
    ALLOW,
    BLOCK
}

enum class CallDecision {
    ALLOWED_ALLOWLIST,
    ALLOWED_REPEAT,
    SILENCED,
    REJECTED,
    FAIL_OPEN
}

data class RepeatCallerConfig(
    val enabled: Boolean = true,
    val thresholdCalls: Int = 5,
    val windowMinutes: Int = 15
)

data class AutoSmsConfig(
    val enabled: Boolean = false,
    val template: String = "",
    val cooldownMinutes: Int = 30
)
