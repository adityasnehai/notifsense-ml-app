package com.notifsense.core

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SafetyStatus(
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false,
    val batteryTempC: Float = 0f,
    val lowMemory: Boolean = false,
    val availMemBytes: Long = 0L,
    val totalMemBytes: Long = 0L,
    val batteryLow: Boolean = false,
    val thermalHigh: Boolean = false,
    val llmMemoryConstrained: Boolean = false,
    val reasons: List<String> = emptyList()
) {
    val canRunLlm: Boolean
        get() = !batteryLow && !llmMemoryConstrained && !thermalHigh

    val canRunHar: Boolean
        get() = !lowMemory && !thermalHigh

    val degradeToRuleOnly: Boolean
        get() = batteryLow || lowMemory || thermalHigh
}

object SafetyGuard {
    private const val LOW_BATTERY_THRESHOLD_PERCENT = 15
    private const val MIN_AVAILABLE_MEM_BYTES_HAR = 900L * 1024L * 1024L
    private const val MIN_AVAILABLE_MEM_BYTES_LLM = 1_500L * 1024L * 1024L
    private const val THERMAL_HIGH_THRESHOLD_C = 42.0f

    private val _statusFlow = MutableStateFlow(SafetyStatus())
    val statusFlow: StateFlow<SafetyStatus> = _statusFlow.asStateFlow()

    fun refresh(context: Context): SafetyStatus {
        val appContext = context.applicationContext
        val batteryIntent = appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) {
            ((level.toFloat() / scale.toFloat()) * 100f).toInt().coerceIn(0, 100)
        } else {
            _statusFlow.value.batteryPercent
        }
        val batteryStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == BatteryManager.BATTERY_STATUS_FULL
        val batteryTempC = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f

        val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memoryInfo)
        val lowMemory = memoryInfo.lowMemory || memoryInfo.availMem < MIN_AVAILABLE_MEM_BYTES_HAR
        val llmMemoryConstrained = memoryInfo.lowMemory || memoryInfo.availMem < MIN_AVAILABLE_MEM_BYTES_LLM

        val batteryLow = batteryPercent < LOW_BATTERY_THRESHOLD_PERCENT && !isCharging
        val thermalHigh = batteryTempC >= THERMAL_HIGH_THRESHOLD_C

        val reasons = buildList {
            if (batteryLow) add("Disabled LLM: low battery ($batteryPercent%).")
            if (lowMemory) {
                add("HAR reduced: low memory (${memoryInfo.availMem / (1024 * 1024)}MB available).")
            }
            if (llmMemoryConstrained) {
                add("Disabled LLM: low memory (${memoryInfo.availMem / (1024 * 1024)}MB available).")
            }
            if (thermalHigh) add("Disabled LLM/HAR: thermal high (${String.format(java.util.Locale.US, "%.1f", batteryTempC)}C).")
        }

        return SafetyStatus(
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            batteryTempC = batteryTempC,
            lowMemory = lowMemory,
            availMemBytes = memoryInfo.availMem,
            totalMemBytes = memoryInfo.totalMem,
            batteryLow = batteryLow,
            thermalHigh = thermalHigh,
            llmMemoryConstrained = llmMemoryConstrained,
            reasons = reasons
        ).also {
            _statusFlow.value = it
        }
    }

    fun canRunLLM(context: Context): Boolean = refresh(context).canRunLlm

    fun canRunHAR(context: Context): Boolean = refresh(context).canRunHar

    fun shouldDegradeToRuleOnly(context: Context): Boolean = refresh(context).degradeToRuleOnly

    fun lastStatus(): SafetyStatus = _statusFlow.value

    fun disableReasonSummary(context: Context): String {
        val reasons = refresh(context).reasons
        return if (reasons.isEmpty()) {
            "All systems healthy."
        } else {
            reasons.joinToString(separator = " ")
        }
    }
}
