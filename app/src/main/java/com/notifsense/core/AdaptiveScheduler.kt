package com.notifsense.core

data class SchedulerDecision(
    val delayMillis: Long,
    val reason: String
)

data class DeviceState(
    val isScreenOn: Boolean = true,
    val isBatteryLow: Boolean = false,
    val batteryPercent: Int = 100,
    val isCharging: Boolean = false
)

enum class ActivityState {
    STILL,
    WALKING,
    RUNNING,
    IN_VEHICLE,
    UNKNOWN
}

class AdaptiveScheduler(
    private val baseIntervalMillis: Long = 2_000L,
    private val minIntervalMillis: Long = 1_000L,
    private val maxIntervalMillis: Long = 15_000L
) {
    fun getNextDelayMillis(
        deviceState: DeviceState,
        activityState: ActivityState
    ): Long {
        return getScheduleDecision(deviceState, activityState).delayMillis
    }

    fun getScheduleDecision(
        deviceState: DeviceState,
        activityState: ActivityState
    ): SchedulerDecision {
        var delay = baseIntervalMillis
        val reasons = mutableListOf("base")

        if (!deviceState.isScreenOn) {
            delay += 3_000L
            reasons += "screen off"
        }

        if (deviceState.isBatteryLow) {
            delay += 4_000L
            reasons += "battery low (${deviceState.batteryPercent}%)"
        }

        when (activityState) {
            ActivityState.STILL -> {
                delay += 3_000L
                reasons += "device still"
            }
            ActivityState.WALKING -> {
                delay -= 500L
                reasons += "walking"
            }
            ActivityState.RUNNING, ActivityState.IN_VEHICLE -> {
                delay -= 1_000L
                reasons += "high movement"
            }
            ActivityState.UNKNOWN -> Unit
        }

        if (deviceState.isCharging && activityState != ActivityState.STILL) {
            delay -= 500L
            reasons += "charging"
        }

        val clamped = delay.coerceIn(minIntervalMillis, maxIntervalMillis)
        return SchedulerDecision(
            delayMillis = clamped,
            reason = reasons.joinToString(separator = ", ")
        )
    }
}
