package com.notifsense.core

import kotlin.math.exp

class TemporalContextBuffer(
    private val windowSize: Int = 10,
    private val emaAlpha: Float = 0.35f,
    private val uncertaintyThreshold: Float = 0.45f
) {
    private val buffer = ArrayDeque<TemporalPrediction>()

    @Synchronized
    fun addPrediction(prediction: TemporalPrediction) {
        buffer.addLast(prediction.copy(probabilities = prediction.probabilities.copyOf()))
        while (buffer.size > windowSize) {
            buffer.removeFirst()
        }
    }

    @Synchronized
    fun getSmoothedPrediction(): ContextPrediction {
        return getSmoothedResult().prediction
    }

    @Synchronized
    fun getSmoothedResult(): SmoothedContextResult {
        if (buffer.isEmpty()) {
            return SmoothedContextResult(ContextPrediction.UNKNOWN, 0f)
        }

        val emaProbabilities = calculateTimeWeightedEma()
        val (emaLabel, emaConfidence) = argmax(emaProbabilities)
        if (emaConfidence >= uncertaintyThreshold) {
            return SmoothedContextResult(
                prediction = ContextPrediction.fromIndex(emaLabel),
                confidence = emaConfidence
            )
        }

        val majorityLabel = majorityVote()
        val majorityConfidence = majorityConfidence(majorityLabel)
        return SmoothedContextResult(
            prediction = majorityLabel,
            confidence = majorityConfidence
        )
    }

    private fun calculateTimeWeightedEma(): FloatArray {
        val labels = ContextPrediction.entries.size
        val first = buffer.first().probabilities.normalized(labels)
        val ema = first.copyOf()

        var previousTimestamp = buffer.first().timestamp
        for (i in 1 until buffer.size) {
            val current = buffer.elementAt(i)
            val normalized = current.probabilities.normalized(labels)
            val gapMs = (current.timestamp - previousTimestamp).coerceAtLeast(0L)
            val gapFactor = (1f / (1f + (gapMs / 1000f) / 2f)).coerceIn(0.35f, 1f)
            val dynamicAlpha = (emaAlpha * gapFactor).coerceIn(0.1f, 0.9f)
            for (idx in ema.indices) {
                ema[idx] = dynamicAlpha * normalized[idx] + (1f - dynamicAlpha) * ema[idx]
            }
            previousTimestamp = current.timestamp
        }

        return ema.normalized(labels)
    }

    private fun majorityVote(): ContextPrediction {
        val now = System.currentTimeMillis()
        val votes = mutableMapOf<ContextPrediction, Double>()

        buffer.forEach { item ->
            val ageHours = ((now - item.timestamp).coerceAtLeast(0L)) / 3_600_000.0
            val weight = exp(-ageHours / 4.0)
            votes[item.predictedLabel] = (votes[item.predictedLabel] ?: 0.0) + weight
        }

        return votes.maxByOrNull { it.value }?.key ?: ContextPrediction.UNKNOWN
    }

    private fun majorityConfidence(label: ContextPrediction): Float {
        if (buffer.isEmpty()) return 0f
        val matches = buffer.count { it.predictedLabel == label }
        return (matches.toFloat() / buffer.size.toFloat()).coerceIn(0f, 1f)
    }

    private fun argmax(values: FloatArray): Pair<Int, Float> {
        if (values.isEmpty()) return 0 to 0f
        var maxIndex = 0
        var maxValue = values[0]
        for (index in 1 until values.size) {
            if (values[index] > maxValue) {
                maxValue = values[index]
                maxIndex = index
            }
        }
        return maxIndex to maxValue
    }

    private fun FloatArray.normalized(size: Int): FloatArray {
        val out = FloatArray(size) { index -> this.getOrElse(index) { 0f } }
        val sum = out.sum()
        if (sum <= 0f) {
            val uniform = 1f / size.toFloat()
            return FloatArray(size) { uniform }
        }
        return FloatArray(size) { index -> out[index] / sum }
    }
}

data class TemporalPrediction(
    val probabilities: FloatArray,
    val predictedLabel: ContextPrediction,
    val timestamp: Long = System.currentTimeMillis()
)

data class SmoothedContextResult(
    val prediction: ContextPrediction,
    val confidence: Float
)
