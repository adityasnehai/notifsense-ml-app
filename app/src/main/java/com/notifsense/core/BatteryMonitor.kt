package com.notifsense.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BatterySnapshot(
    val timestamp: Long = System.currentTimeMillis(),
    val levelPercent: Int = 100,
    val isCharging: Boolean = false,
    val temperatureC: Float = 0f
)

data class BatteryDrainEstimate(
    val sessionDeltaPercent: Float = 0f,
    val harOnlyDrainPerHour: Float = 0f,
    val harLlmDrainPerHour: Float = 0f,
    val modeDrainPerHour: Map<AIMode, Float> = emptyMap()
)

object BatteryMonitor {
    private const val HISTORY_LIMIT = 720

    private val allSamples = ArrayDeque<BatterySnapshot>()
    private val harOnlySamples = ArrayDeque<BatterySnapshot>()
    private val harLlmSamples = ArrayDeque<BatterySnapshot>()
    private val samplesByMode = AIMode.entries.associateWith { ArrayDeque<BatterySnapshot>() }

    private val _currentSnapshotFlow = MutableStateFlow(BatterySnapshot())
    val currentSnapshotFlow: StateFlow<BatterySnapshot> = _currentSnapshotFlow.asStateFlow()

    private val _drainEstimateFlow = MutableStateFlow(BatteryDrainEstimate())
    val drainEstimateFlow: StateFlow<BatteryDrainEstimate> = _drainEstimateFlow.asStateFlow()

    private val _historyFlow = MutableStateFlow<List<BatterySnapshot>>(emptyList())
    val historyFlow: StateFlow<List<BatterySnapshot>> = _historyFlow.asStateFlow()

    @Synchronized
    fun sample(
        context: Context,
        llmUsed: Boolean,
        mode: AIMode = AIMode.FULL
    ) {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val tempTenthC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0

        val levelPercent = if (level >= 0 && scale > 0) {
            ((level.toFloat() / scale.toFloat()) * 100f).toInt().coerceIn(0, 100)
        } else {
            _currentSnapshotFlow.value.levelPercent
        }

        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val snapshot = BatterySnapshot(
            timestamp = System.currentTimeMillis(),
            levelPercent = levelPercent,
            isCharging = charging,
            temperatureC = tempTenthC / 10f
        )

        allSamples.addLast(snapshot)
        trim(allSamples)
        samplesByMode[mode]?.let { modeSamples ->
            modeSamples.addLast(snapshot)
            trim(modeSamples)
        }

        if (llmUsed) {
            harLlmSamples.addLast(snapshot)
            trim(harLlmSamples)
        } else {
            harOnlySamples.addLast(snapshot)
            trim(harOnlySamples)
        }

        _currentSnapshotFlow.value = snapshot
        _historyFlow.value = allSamples.toList()
        _drainEstimateFlow.value = BatteryDrainEstimate(
            sessionDeltaPercent = estimateSessionDelta(allSamples),
            harOnlyDrainPerHour = estimateDrainPerHour(harOnlySamples),
            harLlmDrainPerHour = estimateDrainPerHour(harLlmSamples),
            modeDrainPerHour = samplesByMode.mapValues { (_, modeSamples) ->
                estimateDrainPerHour(modeSamples)
            }
        )
    }

    fun getCurrentSnapshot(): BatterySnapshot = _currentSnapshotFlow.value

    fun getDrainEstimate(): BatteryDrainEstimate = _drainEstimateFlow.value

    fun getHistory(): List<BatterySnapshot> = _historyFlow.value

    @Synchronized
    fun reset() {
        allSamples.clear()
        harOnlySamples.clear()
        harLlmSamples.clear()
        samplesByMode.values.forEach { it.clear() }
        _historyFlow.value = emptyList()
        _drainEstimateFlow.value = BatteryDrainEstimate()
    }

    private fun estimateSessionDelta(samples: ArrayDeque<BatterySnapshot>): Float {
        if (samples.size < 2) return 0f
        val first = samples.first()
        val last = samples.last()
        return (first.levelPercent - last.levelPercent).toFloat().coerceAtLeast(0f)
    }

    private fun estimateDrainPerHour(samples: ArrayDeque<BatterySnapshot>): Float {
        if (samples.size < 2) return 0f
        val first = samples.first()
        val last = samples.last()
        val deltaPercent = (first.levelPercent - last.levelPercent).toFloat().coerceAtLeast(0f)
        val elapsedHours = ((last.timestamp - first.timestamp).coerceAtLeast(1L)).toFloat() / 3_600_000f
        return (deltaPercent / elapsedHours).coerceAtLeast(0f)
    }

    private fun trim(samples: ArrayDeque<BatterySnapshot>) {
        while (samples.size > HISTORY_LIMIT) {
            samples.removeFirst()
        }
    }
}
