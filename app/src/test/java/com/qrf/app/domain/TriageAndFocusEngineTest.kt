package com.qrf.app.domain

import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.domain.model.SourceAccount
import com.qrf.app.domain.model.TriageRule
import com.qrf.app.domain.parser.ParsedMessage
import com.qrf.app.domain.triage.FocusDecision
import com.qrf.app.domain.triage.FocusDecisionEngine
import com.qrf.app.domain.triage.TriageResult
import com.qrf.app.domain.triage.TriageRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriageAndFocusEngineTest {

    private val slackAccount = SourceAccount(
        id = 1L,
        packageName = "com.Slack",
        profileId = 0,
        label = "Work Slack",
        badge = "Slack",
        captureEnabled = true,
        dismissOriginal = false
    )

    private val mainWhatsApp = SourceAccount(
        id = 2L,
        packageName = "com.whatsapp",
        profileId = 0,
        label = "Main WhatsApp",
        badge = "WA",
        captureEnabled = true,
        dismissOriginal = false
    )

    private val dualWhatsApp = SourceAccount(
        id = 3L,
        packageName = "com.whatsapp",
        profileId = 95,
        label = "Dual WhatsApp",
        badge = "WA Dual",
        captureEnabled = true,
        dismissOriginal = false
    )

    @Test
    fun `urgent keyword inside work group fires VIP alert without re-filing conversation out of Work`() {
        val rules = listOf(
            TriageRule(1L, Lane.WORK, MatchType.SENDER_OR_TITLE, "picckr", isVip = false, enabled = true, priority = 1),
            TriageRule(2L, Lane.URGENT, MatchType.KEYWORD, "failed", isVip = true, enabled = true, priority = 10)
        )
        val msg = ParsedMessage("grp_1", "Picckr Ops", "Ada", "Deploy failed on prod", 1000L, false)
        val result = TriageRuleEngine.evaluate(
            slackAccount,
            msg,
            currentConversationLane = Lane.WORK,
            laneOverridden = false,
            rules = rules
        )
        assertEquals(Lane.WORK, result.conversationLane)
        assertEquals(Lane.URGENT, result.messageLane)
        assertTrue(result.isVipAlert)
    }

    @Test
    fun `focus mode stays quiet for normal allowed messages and cancels disallowed OS notifications`() {
        val normalWork = TriageResult(Lane.WORK, Lane.WORK, isVipAlert = false)
        val quietAll = FocusDecisionEngine.decide(FocusMode.ALL, normalWork, dismissOriginalSetting = false, appLockEnabled = true)
        assertFalse(quietAll.postQrfVipAlert)
        assertFalse(quietAll.cancelOriginalOsNotification)
        assertTrue(quietAll.redactLockscreen)

        val disallowedInUrgentOnly = FocusDecisionEngine.decide(FocusMode.URGENT_ONLY, normalWork, dismissOriginalSetting = false, appLockEnabled = true)
        assertFalse(disallowedInUrgentOnly.postQrfVipAlert)
        assertTrue(disallowedInUrgentOnly.cancelOriginalOsNotification)
        assertTrue(disallowedInUrgentOnly.redactLockscreen)
    }

    @Test
    fun `app source rule matches package name, badge, or package with profileId case-insensitively without cross-profile bleed`() {
        val rules = listOf(
            TriageRule(1L, Lane.WORK, MatchType.APP_SOURCE, "com.slack", isVip = false, enabled = true, priority = 1),
            TriageRule(2L, Lane.WORK, MatchType.APP_SOURCE, "wa dual", isVip = false, enabled = true, priority = 1),
            TriageRule(3L, Lane.NOISE, MatchType.APP_SOURCE, "com.whatsapp:0", isVip = false, enabled = true, priority = 1)
        )
        val msg = ParsedMessage("t1", "General", "Sam", "Hello", 1000L, false)

        val slackResult = TriageRuleEngine.evaluate(slackAccount, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.WORK, slackResult.conversationLane)
        assertEquals(Lane.WORK, slackResult.messageLane)
        assertFalse(slackResult.isVipAlert)

        val dualWaResult = TriageRuleEngine.evaluate(dualWhatsApp, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.WORK, dualWaResult.conversationLane)
        assertEquals(Lane.WORK, dualWaResult.messageLane)

        val mainWaResult = TriageRuleEngine.evaluate(mainWhatsApp, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.NOISE, mainWaResult.conversationLane)
        assertEquals(Lane.NOISE, mainWaResult.messageLane)
    }

    @Test
    fun `app source rule matches account label case-insensitively`() {
        val rules = listOf(
            TriageRule(1L, Lane.WORK, MatchType.APP_SOURCE, "work slack", isVip = false, enabled = true, priority = 1)
        )
        val msg = ParsedMessage("t_label", "General", "Sam", "Hello", 1000L, false)

        val slackResult = TriageRuleEngine.evaluate(slackAccount, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.WORK, slackResult.conversationLane)
        assertEquals(Lane.WORK, slackResult.messageLane)

        val mainWaResult = TriageRuleEngine.evaluate(mainWhatsApp, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.DEFAULT, mainWaResult.conversationLane)
        assertEquals(Lane.DEFAULT, mainWaResult.messageLane)
    }

    @Test
    fun `keyword rule uses word and phrase boundaries and matches punctuation-adjacent tokens`() {
        val rules = listOf(
            TriageRule(1L, Lane.URGENT, MatchType.KEYWORD, "down", isVip = true, enabled = true, priority = 10),
            TriageRule(2L, Lane.URGENT, MatchType.KEYWORD, "call", isVip = true, enabled = true, priority = 10),
            TriageRule(3L, Lane.WORK, MatchType.KEYWORD, "otp", isVip = false, enabled = true, priority = 5),
            TriageRule(4L, Lane.URGENT, MatchType.KEYWORD, "failed", isVip = true, enabled = true, priority = 10),
            TriageRule(5L, Lane.URGENT, MatchType.KEYWORD, "prod issue", isVip = true, enabled = true, priority = 10)
        )

        val downloadMsg = ParsedMessage("k1", "General", "Ada", "Please download the report", 1000L, false)
        val downloadResult = TriageRuleEngine.evaluate(slackAccount, downloadMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.DEFAULT, downloadResult.messageLane)
        assertFalse(downloadResult.isVipAlert)

        val basicallyMsg = ParsedMessage("k2", "General", "Ada", "Basically everything is fine", 1001L, false)
        val basicallyResult = TriageRuleEngine.evaluate(slackAccount, basicallyMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.DEFAULT, basicallyResult.messageLane)
        assertFalse(basicallyResult.isVipAlert)

        val otpMsg = ParsedMessage("k3", "Bank", "Bank", "OTP: 482910", 1002L, false)
        val otpResult = TriageRuleEngine.evaluate(slackAccount, otpMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.WORK, otpResult.messageLane)
        assertFalse(otpResult.isVipAlert)

        val failedMsg = ParsedMessage("k4", "Ops", "Ada", "Build failed.", 1003L, false)
        val failedResult = TriageRuleEngine.evaluate(slackAccount, failedMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.URGENT, failedResult.messageLane)
        assertTrue(failedResult.isVipAlert)

        val phraseMsg = ParsedMessage("k5", "Ops", "Ada", "There is a Prod Issue!", 1004L, false)
        val phraseResult = TriageRuleEngine.evaluate(slackAccount, phraseMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.URGENT, phraseResult.messageLane)
        assertTrue(phraseResult.isVipAlert)
    }

    @Test
    fun `lane precedence follows URGENT over WORK over NOISE over DEFAULT and ignores disabled or blank rules`() {
        val rules = listOf(
            TriageRule(1L, Lane.URGENT, MatchType.KEYWORD, "ignored", isVip = true, enabled = false, priority = 100),
            TriageRule(2L, Lane.URGENT, MatchType.KEYWORD, "   ", isVip = true, enabled = true, priority = 100),
            TriageRule(3L, Lane.NOISE, MatchType.APP_SOURCE, "WA", isVip = false, enabled = true, priority = 50),
            TriageRule(4L, Lane.WORK, MatchType.SENDER_OR_TITLE, "engineering", isVip = false, enabled = true, priority = 10),
            TriageRule(5L, Lane.URGENT, MatchType.SENDER_OR_TITLE, "on-call", isVip = true, enabled = true, priority = 1)
        )
        val msg = ParsedMessage("t2", "Engineering On-Call", "Ada", "ignored", 1000L, false)
        val result = TriageRuleEngine.evaluate(mainWhatsApp, msg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.URGENT, result.conversationLane)
        assertEquals(Lane.URGENT, result.messageLane)
        assertTrue(result.isVipAlert)

        val defaultMsg = ParsedMessage("t3", "Random", "Bob", "Hey there", 1000L, false)
        val defaultResult = TriageRuleEngine.evaluate(slackAccount, defaultMsg, currentConversationLane = null, laneOverridden = false, rules = rules)
        assertEquals(Lane.DEFAULT, defaultResult.conversationLane)
        assertEquals(Lane.DEFAULT, defaultResult.messageLane)
        assertFalse(defaultResult.isVipAlert)
    }

    @Test
    fun `laneOverridden true preserves currentConversationLane while still allowing messageLane and isVipAlert on Urgent rules`() {
        val rules = listOf(
            TriageRule(1L, Lane.WORK, MatchType.APP_SOURCE, "com.Slack", isVip = false, enabled = true, priority = 5),
            TriageRule(2L, Lane.URGENT, MatchType.KEYWORD, "down", isVip = true, enabled = true, priority = 10)
        )
        val normalMsg = ParsedMessage("t_override", "Social", "Alice", "Lunch?", 1000L, false)
        val preserved = TriageRuleEngine.evaluate(
            slackAccount,
            normalMsg,
            currentConversationLane = Lane.NOISE,
            laneOverridden = true,
            rules = rules
        )
        assertEquals(Lane.NOISE, preserved.conversationLane)
        assertEquals(Lane.NOISE, preserved.messageLane)
        assertFalse(preserved.isVipAlert)

        val urgentMsg = ParsedMessage("t_override", "Social", "Alice", "Database is down", 1001L, false)
        val urgentInOverridden = TriageRuleEngine.evaluate(
            slackAccount,
            urgentMsg,
            currentConversationLane = Lane.NOISE,
            laneOverridden = true,
            rules = rules
        )
        assertEquals(Lane.NOISE, urgentInOverridden.conversationLane)
        assertEquals(Lane.URGENT, urgentInOverridden.messageLane)
        assertTrue(urgentInOverridden.isVipAlert)
    }

    @Test
    fun `focus mode handles WORK_ONLY, URGENT_ONLY, SILENT, VIP breakthrough, and dismissOriginalSetting`() {
        val normalWork = TriageResult(Lane.WORK, Lane.WORK, isVipAlert = false)
        val normalNoise = TriageResult(Lane.NOISE, Lane.NOISE, isVipAlert = false)
        val vipUrgent = TriageResult(Lane.WORK, Lane.URGENT, isVipAlert = true)
        val vipWork = TriageResult(Lane.WORK, Lane.WORK, isVipAlert = true)

        // WORK_ONLY allows WORK and URGENT, cancels NOISE/DEFAULT
        assertEquals(
            FocusDecision(postQrfVipAlert = false, cancelOriginalOsNotification = false, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.WORK_ONLY, normalWork, dismissOriginalSetting = false, appLockEnabled = false)
        )
        assertEquals(
            FocusDecision(postQrfVipAlert = false, cancelOriginalOsNotification = true, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.WORK_ONLY, normalNoise, dismissOriginalSetting = false, appLockEnabled = false)
        )

        // VIP breakthrough posts QRF VIP alert across SILENT, WORK_ONLY, and URGENT_ONLY
        assertEquals(
            FocusDecision(postQrfVipAlert = true, cancelOriginalOsNotification = true, redactLockscreen = true),
            FocusDecisionEngine.decide(FocusMode.SILENT, vipUrgent, dismissOriginalSetting = false, appLockEnabled = true)
        )
        assertEquals(
            FocusDecision(postQrfVipAlert = true, cancelOriginalOsNotification = false, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.WORK_ONLY, vipWork, dismissOriginalSetting = false, appLockEnabled = false)
        )
        assertEquals(
            FocusDecision(postQrfVipAlert = true, cancelOriginalOsNotification = true, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.URGENT_ONLY, vipWork, dismissOriginalSetting = false, appLockEnabled = false)
        )
        assertEquals(
            FocusDecision(postQrfVipAlert = true, cancelOriginalOsNotification = false, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.URGENT_ONLY, vipUrgent, dismissOriginalSetting = false, appLockEnabled = false)
        )

        // dismissOriginalSetting cancels original OS notification even when FocusMode.ALL allows it
        assertEquals(
            FocusDecision(postQrfVipAlert = false, cancelOriginalOsNotification = true, redactLockscreen = false),
            FocusDecisionEngine.decide(FocusMode.ALL, normalWork, dismissOriginalSetting = true, appLockEnabled = false)
        )
    }
}
