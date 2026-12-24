package com.qrf.app.domain.triage

import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.domain.model.SourceAccount
import com.qrf.app.domain.model.TriageRule
import com.qrf.app.domain.parser.ParsedMessage
import java.util.Locale

data class TriageResult(
    val conversationLane: Lane,
    val messageLane: Lane,
    val isVipAlert: Boolean
)

/**
 * Evaluates user-configured [TriageRule]s against an incoming [ParsedMessage] and [SourceAccount].
 */
object TriageRuleEngine {

    fun evaluate(
        account: SourceAccount,
        message: ParsedMessage,
        currentConversationLane: Lane?,
        laneOverridden: Boolean,
        rules: List<TriageRule>
    ): TriageResult {
        val matchingRules = rules.filter { rule -> matches(rule, account, message) }
        val conversationMatchingRules = matchingRules.filter {
            it.matchType == MatchType.APP_SOURCE || it.matchType == MatchType.SENDER_OR_TITLE
        }

        val conversationLane = if (laneOverridden) {
            currentConversationLane ?: Lane.DEFAULT
        } else {
            highestPrecedenceLane(conversationMatchingRules)
                ?: currentConversationLane
                ?: Lane.DEFAULT
        }

        val messageLane = if (laneOverridden) {
            if (matchingRules.any { it.lane == Lane.URGENT }) {
                Lane.URGENT
            } else {
                conversationLane
            }
        } else {
            highestPrecedenceLane(matchingRules) ?: conversationLane
        }

        val isVipAlert = matchingRules.any { rule ->
            rule.isVip && (!laneOverridden || rule.lane == Lane.URGENT)
        }

        return TriageResult(
            conversationLane = conversationLane,
            messageLane = messageLane,
            isVipAlert = isVipAlert
        )
    }

    private fun matches(
        rule: TriageRule,
        account: SourceAccount,
        message: ParsedMessage
    ): Boolean {
        if (!rule.enabled) return false
        val needle = rule.pattern.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return false

        return when (rule.matchType) {
            MatchType.APP_SOURCE -> matchesAppSource(needle, account)
            MatchType.SENDER_OR_TITLE -> {
                message.sender.lowercase(Locale.ROOT).contains(needle) ||
                    message.threadTitle.lowercase(Locale.ROOT).contains(needle)
            }
            MatchType.KEYWORD -> matchesKeyword(needle, message.text)
        }
    }

    private fun matchesKeyword(needle: String, text: String): Boolean {
        val boundaryRegex = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(needle)}(?![\\p{L}\\p{N}])")
        return boundaryRegex.containsMatchIn(text.lowercase(Locale.ROOT))
    }

    private fun matchesAppSource(needle: String, account: SourceAccount): Boolean {
        val pkg = account.packageName.trim().lowercase(Locale.ROOT)
        val scopedPkg = "$pkg:${account.profileId}"
        val badge = account.badge.trim().lowercase(Locale.ROOT)
        val label = account.label.trim().lowercase(Locale.ROOT)
        return needle == pkg || needle == scopedPkg || needle == badge || needle == label
    }

    private fun highestPrecedenceLane(rules: List<TriageRule>): Lane? {
        return rules.maxWithOrNull(
            compareBy<TriageRule> { laneRank(it.lane) }
                .thenBy { it.priority }
        )?.lane
    }

    private fun laneRank(lane: Lane): Int = when (lane) {
        Lane.URGENT -> 3
        Lane.WORK -> 2
        Lane.NOISE -> 1
        Lane.DEFAULT -> 0
    }
}
