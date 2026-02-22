package com.notifsense.core

import com.notifsense.notifications.NotificationDecision
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AIMode(val storageValue: String, val uiLabel: String) {
    RULE_ONLY("RULE_ONLY", "Rule Only"),
    RULE_PERSONALIZATION("RULE_PERSONALIZATION", "Rule + Personalization"),
    RULE_LLM("RULE_LLM", "Rule + LLM"),
    FULL("FULL", "Full");

    fun allowsPersonalization(): Boolean {
        return this == RULE_PERSONALIZATION || this == FULL
    }

    fun allowsLlm(): Boolean {
        return this == RULE_LLM || this == FULL
    }

    companion object {
        fun fromStorage(value: String?): AIMode {
            return entries.firstOrNull { it.storageValue == value } ?: FULL
        }
    }
}

data class AIModeStats(
    val mode: AIMode,
    val totalSamples: Int = 0,
    val decisionCounts: Map<String, Int> = emptyMap(),
    val averageLatencyMs: Float = 0f,
    val averageContextConfidence: Float = 0f,
    val contextConfidenceDelta: Float = 0f,
    val llmOverrideRate: Float = 0f,
    val personalizationOverrideRate: Float = 0f
)

private data class MutableAIModeStats(
    var totalSamples: Int = 0,
    val decisionCounts: MutableMap<String, Int> = mutableMapOf(),
    var totalLatencyMs: Long = 0L,
    var totalContextConfidence: Float = 0f,
    var confidenceBaseline: Float? = null,
    var totalConfidenceDelta: Float = 0f,
    var llmOverrides: Int = 0,
    var personalizationOverrides: Int = 0
)

object AIModeEvaluator {
    private val stats = AIMode.entries.associateWith { MutableAIModeStats() }.toMutableMap()
    private val _currentModeFlow = MutableStateFlow(AIMode.FULL)
    val currentModeFlow: StateFlow<AIMode> = _currentModeFlow.asStateFlow()

    private val _modeStatsFlow = MutableStateFlow(
        AIMode.entries.associateWith { AIModeStats(mode = it) }
    )
    val modeStatsFlow: StateFlow<Map<AIMode, AIModeStats>> = _modeStatsFlow.asStateFlow()

    @Synchronized
    fun setMode(mode: AIMode) {
        _currentModeFlow.value = mode
    }

    fun currentMode(): AIMode = _currentModeFlow.value

    @Synchronized
    fun recordDecision(
        mode: AIMode,
        ruleDecision: NotificationDecision,
        finalDecision: NotificationDecision,
        llmDecision: NotificationDecision?,
        llmUsed: Boolean,
        personalizationApplied: Boolean,
        latencyMs: Long,
        contextConfidence: Float
    ) {
        val modeStats = stats.getValue(mode)
        modeStats.totalSamples += 1
        modeStats.totalLatencyMs += latencyMs.coerceAtLeast(0L)
        modeStats.totalContextConfidence += contextConfidence.coerceIn(0f, 1f)

        if (modeStats.confidenceBaseline == null) {
            modeStats.confidenceBaseline = contextConfidence.coerceIn(0f, 1f)
        }
        val baseline = modeStats.confidenceBaseline ?: contextConfidence
        modeStats.totalConfidenceDelta += (contextConfidence - baseline)

        val key = finalDecision.name
        modeStats.decisionCounts[key] = (modeStats.decisionCounts[key] ?: 0) + 1

        if (llmUsed && llmDecision != null && llmDecision != ruleDecision) {
            modeStats.llmOverrides += 1
        }
        if (personalizationApplied) {
            modeStats.personalizationOverrides += 1
        }

        _modeStatsFlow.value = AIMode.entries.associateWith { buildStats(it, stats.getValue(it)) }
    }

    @Synchronized
    fun reset() {
        AIMode.entries.forEach { mode ->
            stats[mode] = MutableAIModeStats()
        }
        _modeStatsFlow.value = AIMode.entries.associateWith { AIModeStats(mode = it) }
    }

    private fun buildStats(mode: AIMode, source: MutableAIModeStats): AIModeStats {
        val sampleCount = source.totalSamples.coerceAtLeast(1)
        return AIModeStats(
            mode = mode,
            totalSamples = source.totalSamples,
            decisionCounts = source.decisionCounts.toMap(),
            averageLatencyMs = source.totalLatencyMs.toFloat() / sampleCount.toFloat(),
            averageContextConfidence = source.totalContextConfidence / sampleCount.toFloat(),
            contextConfidenceDelta = source.totalConfidenceDelta / sampleCount.toFloat(),
            llmOverrideRate = source.llmOverrides.toFloat() / sampleCount.toFloat(),
            personalizationOverrideRate = source.personalizationOverrides.toFloat() / sampleCount.toFloat()
        )
    }
}
