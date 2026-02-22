package com.notifsense.llm

import android.app.NotificationManager
import com.notifsense.core.ContextPrediction
import com.notifsense.notifications.NotificationData
import com.notifsense.notifications.NotificationDecision

object LocalReasoningEngine {
    fun reason(
        contextPrediction: ContextPrediction,
        notificationData: NotificationData,
        ruleDecision: NotificationDecision
    ): ReasoningResult {
        val prompt = buildPrompt(contextPrediction, notificationData, ruleDecision)
        var finalDecision = ruleDecision
        val reasons = mutableListOf<String>()

        reasons += "Initial decision from rule engine: $ruleDecision."

        if (notificationData.isOngoing && finalDecision == NotificationDecision.SUPPRESS) {
            finalDecision = NotificationDecision.DELAY
            reasons += "Ongoing notification is delayed instead of suppressed."
        }

        if (isCriticalCategory(notificationData.category) &&
            notificationData.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
            finalDecision != NotificationDecision.ALLOW
        ) {
            finalDecision = NotificationDecision.ALLOW
            reasons += "Critical category with at least default importance is allowed."
        }

        if (contextPrediction == ContextPrediction.SLEEPING &&
            notificationData.importance <= NotificationManager.IMPORTANCE_LOW
        ) {
            finalDecision = NotificationDecision.SUPPRESS
            reasons += "User appears to be sleeping and notification is low-importance."
        }

        val explanation = buildString {
            appendLine(prompt)
            appendLine()
            appendLine("Reasoning:")
            reasons.forEach { appendLine("- $it") }
            appendLine("Final Decision: $finalDecision")
        }.trim()

        return ReasoningResult(
            finalDecision = finalDecision,
            explanation = explanation,
            llmUsed = false,
            llmLatencyMs = 0L,
            tokenBudgetUsed = 0,
            promptPreview = prompt.take(220),
            llmDecision = null,
            llmReason = null
        )
    }

    private fun buildPrompt(
        contextPrediction: ContextPrediction,
        notificationData: NotificationData,
        ruleDecision: NotificationDecision
    ): String {
        val activity = contextPrediction.toPromptLabel()
        val confidence = estimateConfidence(contextPrediction)
        val screenState = inferScreenState(contextPrediction)
        val chargingState = inferChargingState(contextPrediction)
        val category = notificationData.category.uppercase()
        val importance = importanceToLabel(notificationData.importance)

        return buildString {
            appendLine("User Context:")
            appendLine("- Activity: $activity")
            appendLine("- Confidence: $confidence")
            appendLine("- Screen: $screenState")
            appendLine("- Charging: $chargingState")
            appendLine()
            appendLine("Incoming Notification:")
            appendLine("- App: ${notificationData.packageName}")
            appendLine("- Category: $category")
            appendLine("- Importance: $importance")
            appendLine()
            appendLine("Current Rule-Based Decision: $ruleDecision")
            appendLine()
            appendLine("Explain:")
            appendLine("Why was this decision made?")
            appendLine("Should it be overridden?")
        }.trim()
    }

    private fun isCriticalCategory(category: String): Boolean {
        return category.equals("call", ignoreCase = true) ||
            category.equals("alarm", ignoreCase = true) ||
            category.equals("msg", ignoreCase = true) ||
            category.equals("message", ignoreCase = true) ||
            category.equals("event", ignoreCase = true)
    }

    private fun estimateConfidence(contextPrediction: ContextPrediction): String {
        val confidence = when (contextPrediction) {
            ContextPrediction.SLEEPING -> 0.92f
            ContextPrediction.IN_MEETING -> 0.88f
            ContextPrediction.WALKING -> 0.85f
            ContextPrediction.STATIONARY -> 0.90f
            ContextPrediction.RUNNING -> 0.84f
            ContextPrediction.DRIVING -> 0.83f
            ContextPrediction.EXERCISING -> 0.82f
            ContextPrediction.COMMUTING -> 0.80f
            ContextPrediction.UNKNOWN -> 0.50f
        }
        return String.format(java.util.Locale.US, "%.2f", confidence)
    }

    private fun inferScreenState(contextPrediction: ContextPrediction): String {
        return when (contextPrediction) {
            ContextPrediction.SLEEPING -> "OFF"
            ContextPrediction.IN_MEETING -> "OFF"
            else -> "ON"
        }
    }

    private fun inferChargingState(contextPrediction: ContextPrediction): String {
        return when (contextPrediction) {
            ContextPrediction.SLEEPING -> "YES"
            else -> "UNKNOWN"
        }
    }

    private fun importanceToLabel(importance: Int): String {
        return when (importance) {
            NotificationManager.IMPORTANCE_NONE -> "NONE"
            NotificationManager.IMPORTANCE_MIN -> "MIN"
            NotificationManager.IMPORTANCE_LOW -> "LOW"
            NotificationManager.IMPORTANCE_DEFAULT -> "DEFAULT"
            NotificationManager.IMPORTANCE_HIGH -> "HIGH"
            NotificationManager.IMPORTANCE_MAX -> "MAX"
            else -> "UNKNOWN"
        }
    }

    private fun ContextPrediction.toPromptLabel(): String {
        return when (this) {
            ContextPrediction.IN_MEETING -> "InMeeting"
            ContextPrediction.SLEEPING -> "Sleeping"
            ContextPrediction.WALKING -> "Walking"
            ContextPrediction.STATIONARY -> "Stationary"
            else -> name.lowercase()
                .split("_")
                .joinToString(separator = "") { part ->
                    part.replaceFirstChar { c ->
                        if (c.isLowerCase()) c.titlecase() else c.toString()
                    }
                }
        }
    }
}
