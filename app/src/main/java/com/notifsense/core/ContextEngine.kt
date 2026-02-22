package com.notifsense.core

import android.util.Log
import com.notifsense.sensors.SensorSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ContextPrediction {
    STATIONARY,
    WALKING,
    RUNNING,
    DRIVING,
    IN_MEETING,
    SLEEPING,
    EXERCISING,
    COMMUTING,
    UNKNOWN;

    companion object {
        fun fromIndex(index: Int): ContextPrediction {
            return entries.getOrElse(index) { UNKNOWN }
        }
    }
}

class ContextEngine(
    private val pytorchInference: PytorchInference,
    private val featureBuilder: FeatureBuilder = FeatureBuilder(),
    private val temporalContextBuffer: TemporalContextBuffer = TemporalContextBuffer()
) {
    fun evaluate(
        snapshot: SensorSnapshot,
        deviceState: DeviceState = DeviceState(),
        activityState: ActivityState = ActivityState.UNKNOWN,
        activityConfidence: Float = 0f,
        timestampMs: Long = System.currentTimeMillis()
    ): ContextPrediction {
        val inferenceStart = System.nanoTime()
        val features = featureBuilder.build(
            snapshot = snapshot,
            deviceState = deviceState,
            activityState = activityState,
            activityConfidence = activityConfidence,
            timestampMs = timestampMs
        )
        val output = pytorchInference.run(features)
        val inferenceLatencyMs = (System.nanoTime() - inferenceStart) / 1_000_000
        PerformanceMonitor.recordInferenceLatency(inferenceLatencyMs)
        SystemPerformanceMonitor.recordHarInferenceLatency(inferenceLatencyMs)

        val probabilities = toProbabilities(output)
        val rawPrediction = inferContext(probabilities)
        val rawConfidence = probabilities.maxOrNull() ?: 0f

        val smoothingStart = System.nanoTime()
        temporalContextBuffer.addPrediction(
            TemporalPrediction(
                probabilities = probabilities,
                predictedLabel = rawPrediction
            )
        )
        val smoothed = temporalContextBuffer.getSmoothedResult()
        val smoothingLatencyMs = (System.nanoTime() - smoothingStart) / 1_000_000
        PerformanceMonitor.recordSmoothingLatency(smoothingLatencyMs)

        setLatestRawContext(rawPrediction)
        setLatestRawScores(probabilities.toList())
        setLatestSmoothedContext(smoothed.prediction)
        setLatestSmoothedConfidence(smoothed.confidence)
        setLatestConfidence(rawConfidence)

        val finalPrediction = if (isTemporalSmoothingEnabled()) {
            smoothed.prediction
        } else {
            rawPrediction
        }

        setLatestContext(finalPrediction)
        PerformanceMonitor.recordPrediction(finalPrediction, rawConfidence)

        Log.d(TAG, "Model output: ${output.joinToString(prefix = "[", postfix = "]")}")
        Log.d(
            TAG,
            "Raw=$rawPrediction Smoothed=${smoothed.prediction} " +
                "Final=$finalPrediction confidence=$rawConfidence"
        )
        return finalPrediction
    }

    fun getLatestContext(): ContextPrediction {
        return Companion.getLatestContext()
    }

    fun setTemporalSmoothingEnabled(enabled: Boolean) {
        Companion.setTemporalSmoothingEnabled(enabled)
    }

    private fun inferContext(probabilities: FloatArray): ContextPrediction {
        if (probabilities.isEmpty()) return ContextPrediction.UNKNOWN

        var maxIndex = 0
        var maxValue = probabilities[0]
        for (index in 1 until probabilities.size) {
            if (probabilities[index] > maxValue) {
                maxValue = probabilities[index]
                maxIndex = index
            }
        }
        return ContextPrediction.fromIndex(maxIndex)
    }

    private fun toProbabilities(output: FloatArray): FloatArray {
        if (output.isEmpty()) {
            val uniform = 1f / ContextPrediction.entries.size.toFloat()
            return FloatArray(ContextPrediction.entries.size) { uniform }
        }

        val maxLogit = output.maxOrNull() ?: 0f
        val expValues = FloatArray(output.size)
        var sum = 0f
        for (i in output.indices) {
            val value = kotlin.math.exp((output[i] - maxLogit).toDouble()).toFloat()
            expValues[i] = value
            sum += value
        }

        if (sum <= 0f) {
            val uniform = 1f / output.size.toFloat()
            return FloatArray(output.size) { uniform }
        }
        return FloatArray(output.size) { index -> expValues[index] / sum }
    }

    companion object {
        private const val TAG = "ContextEngine"

        private val _latestContextFlow = MutableStateFlow(ContextPrediction.STATIONARY)
        val latestContextFlow: StateFlow<ContextPrediction> = _latestContextFlow.asStateFlow()

        private val _latestRawContextFlow = MutableStateFlow(ContextPrediction.STATIONARY)
        val latestRawContextFlow: StateFlow<ContextPrediction> = _latestRawContextFlow.asStateFlow()

        private val _latestSmoothedContextFlow = MutableStateFlow(ContextPrediction.STATIONARY)
        val latestSmoothedContextFlow: StateFlow<ContextPrediction> =
            _latestSmoothedContextFlow.asStateFlow()

        private val _latestRawScoresFlow = MutableStateFlow<List<Float>>(emptyList())
        val latestRawScoresFlow: StateFlow<List<Float>> = _latestRawScoresFlow.asStateFlow()

        private val _latestConfidenceFlow = MutableStateFlow(0f)
        val latestConfidenceFlow: StateFlow<Float> = _latestConfidenceFlow.asStateFlow()

        private val _latestSmoothedConfidenceFlow = MutableStateFlow(0f)
        val latestSmoothedConfidenceFlow: StateFlow<Float> =
            _latestSmoothedConfidenceFlow.asStateFlow()

        private val _temporalSmoothingEnabledFlow = MutableStateFlow(true)
        val temporalSmoothingEnabledFlow: StateFlow<Boolean> =
            _temporalSmoothingEnabledFlow.asStateFlow()

        @Volatile
        private var latestContext: ContextPrediction = ContextPrediction.STATIONARY

        fun getLatestContext(): ContextPrediction = latestContext

        private fun setLatestContext(contextPrediction: ContextPrediction) {
            latestContext = contextPrediction
            _latestContextFlow.value = contextPrediction
        }

        private fun setLatestRawContext(contextPrediction: ContextPrediction) {
            _latestRawContextFlow.value = contextPrediction
        }

        private fun setLatestSmoothedContext(contextPrediction: ContextPrediction) {
            _latestSmoothedContextFlow.value = contextPrediction
        }

        private fun setLatestRawScores(scores: List<Float>) {
            _latestRawScoresFlow.value = scores
        }

        private fun setLatestConfidence(confidence: Float) {
            _latestConfidenceFlow.value = confidence.coerceIn(0f, 1f)
        }

        private fun setLatestSmoothedConfidence(confidence: Float) {
            _latestSmoothedConfidenceFlow.value = confidence.coerceIn(0f, 1f)
        }

        fun setTemporalSmoothingEnabled(enabled: Boolean) {
            _temporalSmoothingEnabledFlow.value = enabled
        }

        fun isTemporalSmoothingEnabled(): Boolean = _temporalSmoothingEnabledFlow.value
    }
}
