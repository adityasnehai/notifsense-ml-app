package com.notifsense.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Log

class SensorCollector(
    context: Context,
    private val onSnapshot: ((SensorSnapshot) -> Unit)? = null
) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    @Volatile private var ax: Float = 0f
    @Volatile private var ay: Float = 0f
    @Volatile private var az: Float = 0f
    @Volatile private var gx: Float = 0f
    @Volatile private var gy: Float = 0f
    @Volatile private var gz: Float = 0f

    @Volatile private var started = false

    fun start() {
        if (started) return

        if (accelerometer != null) {
            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        } else {
            Log.w(TAG, "Accelerometer not available")
        }

        if (gyroscope != null) {
            sensorManager.registerListener(this, gyroscope, SensorManager.SENSOR_DELAY_GAME)
        } else {
            Log.w(TAG, "Gyroscope not available")
        }

        started = true
    }

    fun stop() {
        if (!started) return
        sensorManager.unregisterListener(this)
        started = false
    }

    fun latestSnapshot(): SensorSnapshot = SensorSnapshot(
        ax = ax,
        ay = ay,
        az = az,
        gx = gx,
        gy = gy,
        gz = gz
    )

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                ax = event.values[0]
                ay = event.values[1]
                az = event.values[2]
            }
            Sensor.TYPE_GYROSCOPE -> {
                gx = event.values[0]
                gy = event.values[1]
                gz = event.values[2]
            }
        }
        onSnapshot?.invoke(latestSnapshot())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        private const val TAG = "SensorCollector"
    }
}

data class SensorSnapshot(
    val ax: Float,
    val ay: Float,
    val az: Float,
    val gx: Float,
    val gy: Float,
    val gz: Float
)
