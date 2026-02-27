package com.notifsense.llm

import android.app.NotificationManager
import com.notifsense.core.ContextPrediction
import com.notifsense.notifications.NotificationData
import com.notifsense.notifications.NotificationDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalReasoningEngineTest {

    @Test
    fun ongoingNotification_isDelayedWhenRuleSuppresses() {
        val result = LocalReasoningEngine.reason(
            contextPrediction = ContextPrediction.IN_MEETING,
            notificationData = notification(isOngoing = true),
            ruleDecision = NotificationDecision.SUPPRESS
        )

        assertEquals(NotificationDecision.DELAY, result.finalDecision)
        assertFalse(result.llmUsed)
    }

    @Test
    fun criticalCategory_isAllowedWhenImportanceIsAtLeastDefault() {
        val result = LocalReasoningEngine.reason(
            contextPrediction = ContextPrediction.IN_MEETING,
            notificationData = notification(
                category = "alarm",
                importance = NotificationManager.IMPORTANCE_DEFAULT
            ),
            ruleDecision = NotificationDecision.DELAY
        )

        assertEquals(NotificationDecision.ALLOW, result.finalDecision)
    }

    @Test
    fun sleepingLowImportance_remainsSuppressed() {
        val result = LocalReasoningEngine.reason(
            contextPrediction = ContextPrediction.SLEEPING,
            notificationData = notification(
                importance = NotificationManager.IMPORTANCE_LOW
            ),
            ruleDecision = NotificationDecision.ALLOW
        )

        assertEquals(NotificationDecision.SUPPRESS, result.finalDecision)
    }

    @Test
    fun explanationContainsPromptAndFinalDecision() {
        val result = LocalReasoningEngine.reason(
            contextPrediction = ContextPrediction.WALKING,
            notificationData = notification(),
            ruleDecision = NotificationDecision.DELAY
        )

        assertTrue(result.explanation.contains("User Context:"))
        assertTrue(result.explanation.contains("Final Decision:"))
    }

    private fun notification(
        packageName: String = "com.example.app",
        category: String = "social",
        importance: Int = NotificationManager.IMPORTANCE_DEFAULT,
        isOngoing: Boolean = false
    ): NotificationData {
        return NotificationData(
            packageName = packageName,
            category = category,
            importance = importance,
            isOngoing = isOngoing,
            timestamp = 0L,
            channelId = null
        )
    }
}
