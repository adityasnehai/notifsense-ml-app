package com.notifsense.sensors

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import com.notifsense.core.DeviceState

class DeviceStateCollector(
    private val context: Context,
    private val onDeviceStateChanged: ((DeviceState) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    @Volatile
    private var currentState: DeviceState = readCurrentState()

    private var started = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val newState = readCurrentState(intent)
            if (newState != currentState) {
                currentState = newState
                onDeviceStateChanged?.invoke(newState)
            }
        }
    }

    fun start() {
        if (started) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        appContext.registerReceiver(receiver, filter)
        currentState = readCurrentState()
        onDeviceStateChanged?.invoke(currentState)
        started = true
    }

    fun stop() {
        if (!started) return
        runCatching { appContext.unregisterReceiver(receiver) }
        started = false
    }

    fun latestState(): DeviceState = currentState

    private fun readCurrentState(latestIntent: Intent? = null): DeviceState {
        val batteryIntent = latestIntent ?: appContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) {
            ((level.toFloat() / scale.toFloat()) * 100f).toInt().coerceIn(0, 100)
        } else {
            100
        }

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        return DeviceState(
            isScreenOn = powerManager.isInteractive,
            isBatteryLow = batteryPercent < LOW_BATTERY_THRESHOLD_PERCENT,
            batteryPercent = batteryPercent,
            isCharging = isCharging
        )
    }

    companion object {
        private const val LOW_BATTERY_THRESHOLD_PERCENT = 20
    }
}
