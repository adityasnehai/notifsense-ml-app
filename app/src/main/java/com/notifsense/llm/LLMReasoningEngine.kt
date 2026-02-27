package com.notifsense.llm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.notifsense.core.ActivityState
import com.notifsense.core.ContextPrediction
import com.notifsense.core.DeviceState
import com.notifsense.notifications.NotificationData
import com.notifsense.notifications.NotificationDecision

object LLMReasoningEngine {
    private const val TAG = "LLMReasoningEngine"
    private const val TOKEN_BUDGET = 16
    private const val MAX_REASON_CHARS = 180

    private val decisionRegex = Regex(
        pattern = "^\\s*Decision\\s*:\\s*(ALLOW|DELAY|SUPPRESS)\\s*$",
        options = setOf(RegexOption.MULTILINE)
    )
    private val reasonRegex = Regex(
        pattern = "^\\s*Reason\\s*:\\s*(.+)\\s*$",
        options = setOf(RegexOption.MULTILINE)
    )

    suspend fun reason(
        appContext: Context,
        contextPrediction: ContextPrediction,
        harPrediction: ContextPrediction,
        harConfidence: Float,
        activityState: ActivityState,
        activityConfidence: Float,
        contextConflict: Boolean,
        notificationData: NotificationData,
        ruleDecision: NotificationDecision,
        personalizationBiasScore: Float,
        deviceState: DeviceState
    ): ReasoningResult {
        val prompt = buildPrompt(
            contextPrediction = contextPrediction,
            harPrediction = harPrediction,
            harConfidence = harConfidence,
            activityState = activityState,
            activityConfidence = activityConfidence,
            contextConflict = contextConflict,
            notificationData = notificationData,
            ruleDecision = ruleDecision,
            personalizationBiasScore = personalizationBiasScore,
            deviceState = deviceState
        )
        val start = SystemClock.elapsedRealtime()

        if (!LlamaRuntime.init(appContext)) {
            return fallback(
                ruleDecision = ruleDecision,
                prompt = prompt,
                latencyMs = SystemClock.elapsedRealtime() - start,
                reason = "Model init failed."
            )
        }

        val response = LlamaRuntime.generate(
            prompt = prompt,
            maxTokens = TOKEN_BUDGET,
            // Allow both required output lines ("Decision" + "Reason") before stopping generation.
            stop = "\n\n"
        )?.trim()
        val latencyMs = SystemClock.elapsedRealtime() - start

        if (response.isNullOrBlank()) {
            return fallback(
                ruleDecision = ruleDecision,
                prompt = prompt,
                latencyMs = latencyMs,
                reason = "Empty LLM output."
            )
        }

        val parsedDecision = parseDecision(response)
        val parsedReason = parseReason(response)
        if (parsedDecision == null || parsedReason.isBlank()) {
            return fallback(
                ruleDecision = ruleDecision,
                prompt = prompt,
                latencyMs = latencyMs,
                reason = "Strict parser failed."
            )
        }

        return ReasoningResult(
            finalDecision = parsedDecision,
            explanation = parsedReason,
            llmUsed = true,
            llmLatencyMs = latencyMs,
            tokenBudgetUsed = TOKEN_BUDGET,
            promptPreview = summarizePrompt(prompt),
            llmDecision = parsedDecision,
            llmReason = parsedReason
        )
    }

    private fun fallback(
        ruleDecision: NotificationDecision,
        prompt: String,
        latencyMs: Long,
        reason: String
    ): ReasoningResult {
        Log.w(TAG, reason)
        return ReasoningResult(
            finalDecision = ruleDecision,
            explanation = "LLM fallback: $reason",
            llmUsed = false,
            llmLatencyMs = latencyMs.coerceAtLeast(0L),
            tokenBudgetUsed = TOKEN_BUDGET,
            promptPreview = summarizePrompt(prompt),
            llmDecision = null,
            llmReason = null
        )
    }

    private fun parseDecision(text: String): NotificationDecision? {
        val decision = decisionRegex.find(text)?.groupValues?.getOrNull(1) ?: return null
        return when (decision) {
            "ALLOW" -> NotificationDecision.ALLOW
            "DELAY" -> NotificationDecision.DELAY
            "SUPPRESS" -> NotificationDecision.SUPPRESS
            else -> null
        }
    }

    private fun parseReason(text: String): String {
        return reasonRegex.find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.take(MAX_REASON_CHARS)
            .orEmpty()
    }

    private fun buildPrompt(
        contextPrediction: ContextPrediction,
        harPrediction: ContextPrediction,
        harConfidence: Float,
        activityState: ActivityState,
        activityConfidence: Float,
        contextConflict: Boolean,
        notificationData: NotificationData,
        ruleDecision: NotificationDecision,
        personalizationBiasScore: Float,
        deviceState: DeviceState
    ): String {
        return buildString {
            appendLine("SYSTEM:")
            appendLine("You are a mobile notification assistant.")
            appendLine("You must output EXACTLY:")
            appendLine("Decision: ALLOW|DELAY|SUPPRESS")
            appendLine("Reason: <one short sentence>")
            appendLine()
            appendLine("USER:")
            appendLine("fusedContext=${contextPrediction.name}")
            appendLine("harContext=${harPrediction.name}")
            appendLine("harConfidence=${String.format(java.util.Locale.US, "%.3f", harConfidence.coerceIn(0f, 1f))}")
            appendLine("googleActivity=${activityState.name}")
            appendLine("googleActivityConfidence=${String.format(java.util.Locale.US, "%.3f", activityConfidence.coerceIn(0f, 1f))}")
            appendLine("contextConflict=${if (contextConflict) "YES" else "NO"}")
            appendLine("battery=${deviceState.batteryPercent} charging=${deviceState.isCharging}")
            appendLine("screenOn=${deviceState.isScreenOn}")
            appendLine("pkg=${notificationData.packageName}")
            appendLine("category=${notificationData.category}")
            appendLine("importance=${notificationData.importance}")
            appendLine("ongoing=${notificationData.isOngoing}")
            appendLine("ruleDecision=${ruleDecision.name}")
            appendLine("personalizationBias=${String.format(java.util.Locale.US, "%.3f", personalizationBiasScore)}")
        }.trim()
    }

    private fun summarizePrompt(prompt: String): String {
        val redacted = prompt
            .replace(Regex("pkg=.+"), "pkg=<redacted>")
            .replace(Regex("channelId=.+"), "channelId=<redacted>")
        return redacted.take(260)
    }
}
