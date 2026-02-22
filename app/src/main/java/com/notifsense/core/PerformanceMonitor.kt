package com.notifsense.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PerformanceMetrics(
    val inferenceLatencyMs: Long = 0L,
    val smoothingLatencyMs: Long = 0L,
    val contextChangeFrequencyPerMinute: Float = 0f,
    val averagePredictionConfidence: Float = 0f,
    val contextStabilityScore: Float = 1f
)

object PerformanceMonitor {
    private const val CONFIDENCE_WINDOW = 30
    private const val CHANGE_WINDOW_MS = 60_000L

    private val confidenceHistory = ArrayDeque<Float>()
    private val contextChangeTimestamps = ArrayDeque<Long>()

    private var lastContext: ContextPrediction? = null

    private val _metricsFlow = MutableStateFlow(PerformanceMetrics())
    val metricsFlow: StateFlow<PerformanceMetrics> = _metricsFlow.asStateFlow()

    @Synchronized
    fun recordInferenceLatency(latencyMs: Long) {
        _metricsFlow.value = _metricsFlow.value.copy(inferenceLatencyMs = latencyMs)
    }

    @Synchronized
    fun recordSmoothingLatency(latencyMs: Long) {
        _metricsFlow.value = _metricsFlow.value.copy(smoothingLatencyMs = latencyMs)
    }

    @Synchronized
    fun recordPrediction(contextPrediction: ContextPrediction, confidence: Float) {
        val now = System.currentTimeMillis()

        confidenceHistory.addLast(confidence.coerceIn(0f, 1f))
        while (confidenceHistory.size > CONFIDENCE_WINDOW) {
            confidenceHistory.removeFirst()
        }
        val averageConfidence = if (confidenceHistory.isEmpty()) {
            0f
        } else {
            confidenceHistory.average().toFloat()
        }

        if (lastContext != null && lastContext != contextPrediction) {
            contextChangeTimestamps.addLast(now)
        }
        lastContext = contextPrediction

        while (contextChangeTimestamps.isNotEmpty() &&
            now - contextChangeTimestamps.first() > CHANGE_WINDOW_MS
        ) {
            contextChangeTimestamps.removeFirst()
        }

        val changeFrequency = contextChangeTimestamps.size.toFloat()
        val stabilityScore = (1f - (changeFrequency / 10f)).coerceIn(0f, 1f)

        _metricsFlow.value = _metricsFlow.value.copy(
            contextChangeFrequencyPerMinute = changeFrequency,
            averagePredictionConfidence = averageConfidence,
            contextStabilityScore = stabilityScore
        )
    }
}
