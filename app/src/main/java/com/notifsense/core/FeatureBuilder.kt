package com.notifsense.core

import com.notifsense.sensors.SensorSnapshot
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tanh
import java.util.Calendar

class FeatureBuilder {
    private val axHistory = ArrayDeque<Float>()
    private val ayHistory = ArrayDeque<Float>()
    private val azHistory = ArrayDeque<Float>()
    private val gxHistory = ArrayDeque<Float>()
    private val gyHistory = ArrayDeque<Float>()
    private val gzHistory = ArrayDeque<Float>()
    private val accelMagHistory = ArrayDeque<Float>()
    private val gyroMagHistory = ArrayDeque<Float>()
    private val linearAccelHistory = ArrayDeque<Float>()

    @Volatile
    private var lastAccelMag: Float = 0f

    @Volatile
    private var lastGyroMag: Float = 0f

    @Volatile
    private var lastTimestampMs: Long = 0L

    fun build(
        snapshot: SensorSnapshot,
        deviceState: DeviceState = DeviceState(),
        activityState: ActivityState = ActivityState.UNKNOWN,
        activityConfidence: Float = 0f,
        timestampMs: Long = System.currentTimeMillis()
    ): FloatArray {
        val features = FloatArray(PytorchInference.FEATURE_SIZE)
        val accelMag = magnitude(snapshot.ax, snapshot.ay, snapshot.az)
        val gyroMag = magnitude(snapshot.gx, snapshot.gy, snapshot.gz)
        val linearAccel = abs(accelMag - GRAVITY)

        val dtSec = if (lastTimestampMs > 0L) {
            ((timestampMs - lastTimestampMs).coerceAtLeast(1L) / 1000f).coerceAtMost(5f)
        } else {
            1f
        }
        val accelJerk = ((accelMag - lastAccelMag) / dtSec).coerceIn(-100f, 100f)
        val gyroJerk = ((gyroMag - lastGyroMag) / dtSec).coerceIn(-100f, 100f)

        appendHistory(axHistory, snapshot.ax)
        appendHistory(ayHistory, snapshot.ay)
        appendHistory(azHistory, snapshot.az)
        appendHistory(gxHistory, snapshot.gx)
        appendHistory(gyHistory, snapshot.gy)
        appendHistory(gzHistory, snapshot.gz)
        appendHistory(accelMagHistory, accelMag)
        appendHistory(gyroMagHistory, gyroMag)
        appendHistory(linearAccelHistory, linearAccel)

        features[0] = snapshot.ax
        features[1] = snapshot.ay
        features[2] = snapshot.az
        features[3] = snapshot.gx
        features[4] = snapshot.gy
        features[5] = snapshot.gz
        features[6] = accelMag
        features[7] = gyroMag
        features[8] = linearAccel
        features[9] = accelJerk
        features[10] = gyroJerk
        features[11] = abs(snapshot.ax)
        features[12] = abs(snapshot.ay)
        features[13] = abs(snapshot.az)
        features[14] = abs(snapshot.gx)
        features[15] = abs(snapshot.gy)
        features[16] = abs(snapshot.gz)
        features[17] = snapshot.ax * snapshot.ax
        features[18] = snapshot.ay * snapshot.ay
        features[19] = snapshot.az * snapshot.az
        features[20] = snapshot.gx * snapshot.gx
        features[21] = snapshot.gy * snapshot.gy
        features[22] = snapshot.gz * snapshot.gz
        features[23] = tanh(snapshot.ax / 12f).toFloat()
        features[24] = tanh(snapshot.ay / 12f).toFloat()
        features[25] = tanh(snapshot.az / 12f).toFloat()
        features[26] = tanh(snapshot.gx / 8f).toFloat()
        features[27] = tanh(snapshot.gy / 8f).toFloat()
        features[28] = tanh(snapshot.gz / 8f).toFloat()

        features[29] = mean(axHistory)
        features[30] = mean(ayHistory)
        features[31] = mean(azHistory)
        features[32] = mean(gxHistory)
        features[33] = mean(gyHistory)
        features[34] = mean(gzHistory)
        features[35] = std(axHistory, features[29])
        features[36] = std(ayHistory, features[30])
        features[37] = std(azHistory, features[31])
        features[38] = std(gxHistory, features[32])
        features[39] = std(gyHistory, features[33])
        features[40] = std(gzHistory, features[34])
        features[41] = mean(accelMagHistory)
        features[42] = std(accelMagHistory, features[41])
        features[43] = mean(gyroMagHistory)
        features[44] = std(gyroMagHistory, features[43])
        features[45] = mean(linearAccelHistory)
        features[46] = std(linearAccelHistory, features[45])
        features[47] = rms(accelMagHistory)
        features[48] = rms(gyroMagHistory)
        features[49] = range(accelMagHistory)
        features[50] = range(gyroMagHistory)
        features[51] = quantile(accelMagHistory, 0.25f)
        features[52] = quantile(accelMagHistory, 0.75f)
        features[53] = quantile(gyroMagHistory, 0.25f)
        features[54] = quantile(gyroMagHistory, 0.75f)
        features[55] = trend(accelMagHistory)
        features[56] = trend(gyroMagHistory)
        features[57] = (deviceState.batteryPercent.coerceIn(0, 100) / 100f)
        features[58] = if (deviceState.isCharging) 1f else 0f
        features[59] = if (deviceState.isScreenOn) 1f else 0f
        features[60] = if (deviceState.isBatteryLow) 1f else 0f
        features[61] = if (activityState == ActivityState.STILL) 1f else 0f
        features[62] = if (activityState == ActivityState.WALKING) 1f else 0f
        features[63] = if (activityState == ActivityState.RUNNING) 1f else 0f
        features[64] = if (activityState == ActivityState.IN_VEHICLE) 1f else 0f
        features[65] = if (activityState == ActivityState.UNKNOWN) 1f else 0f
        features[66] = activityConfidence.coerceIn(0f, 1f)

        val calendar = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val localHour = calendar.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
        val hourRad = (2.0 * PI * (localHour.toDouble() / 24.0))
        features[67] = kotlin.math.sin(hourRad).toFloat()
        features[68] = kotlin.math.cos(hourRad).toFloat()
        val dayOfWeekIndex = (calendar.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)
        val dayRad = (2.0 * PI * (dayOfWeekIndex.toDouble() / 7.0))
        features[69] = kotlin.math.sin(dayRad).toFloat()
        features[70] = kotlin.math.cos(dayRad).toFloat()
        features[71] = if (linearAccel < 1.2f) 1f else 0f
        features[72] = if (linearAccel in 1.2f..3.2f) 1f else 0f
        features[73] = if (linearAccel > 3.2f) 1f else 0f
        features[74] = (accelMag / (gyroMag + EPSILON)).coerceIn(0f, 50f)
        features[75] = (accelMagHistory.size.toFloat() / HISTORY_WINDOW_SIZE.toFloat()).coerceIn(0f, 1f)
        features[76] = (linearAccel / GRAVITY).coerceIn(0f, 3f)
        features[77] = (linearAccel / (accelMag + EPSILON)).coerceIn(0f, 1f)
        features[78] = (dtSec / 2f).coerceIn(0f, 1f)

        lastAccelMag = accelMag
        lastGyroMag = gyroMag
        lastTimestampMs = timestampMs
        return features
    }

    private fun appendHistory(buffer: ArrayDeque<Float>, value: Float) {
        buffer.addLast(value)
        while (buffer.size > HISTORY_WINDOW_SIZE) {
            buffer.removeFirst()
        }
    }

    private fun mean(values: ArrayDeque<Float>): Float {
        if (values.isEmpty()) return 0f
        return (values.sum() / values.size.toFloat())
    }

    private fun std(values: ArrayDeque<Float>, mean: Float): Float {
        if (values.isEmpty()) return 0f
        val variance = values.fold(0.0) { acc, value ->
            val delta = value - mean
            acc + delta * delta
        } / values.size.toDouble()
        return sqrt(variance).toFloat()
    }

    private fun rms(values: ArrayDeque<Float>): Float {
        if (values.isEmpty()) return 0f
        val meanSquare = values.fold(0.0) { acc, value ->
            acc + value * value
        } / values.size.toDouble()
        return sqrt(meanSquare).toFloat()
    }

    private fun range(values: ArrayDeque<Float>): Float {
        if (values.isEmpty()) return 0f
        return (values.maxOrNull() ?: 0f) - (values.minOrNull() ?: 0f)
    }

    private fun quantile(values: ArrayDeque<Float>, q: Float): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        val clampedQ = q.coerceIn(0f, 1f)
        val index = ((sorted.lastIndex) * clampedQ).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[index]
    }

    private fun trend(values: ArrayDeque<Float>): Float {
        if (values.size < 2) return 0f
        return values.last() - values.first()
    }

    private fun magnitude(x: Float, y: Float, z: Float): Float {
        return sqrt((x * x + y * y + z * z).toDouble()).toFloat()
    }

    companion object {
        private const val HISTORY_WINDOW_SIZE = 24
        private const val GRAVITY = 9.81f
        private const val EPSILON = 1e-6f
    }
}
