package com.notifsense.llm

import com.notifsense.notifications.NotificationDecision

data class ReasoningResult(
    val finalDecision: NotificationDecision,
    val explanation: String,
    val llmUsed: Boolean,
    val llmLatencyMs: Long,
    val tokenBudgetUsed: Int,
    val promptPreview: String,
    val llmDecision: NotificationDecision?,
    val llmReason: String?
)
