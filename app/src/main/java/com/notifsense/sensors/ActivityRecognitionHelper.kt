package com.notifsense.sensors

import android.annotation.SuppressLint
import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity
import com.notifsense.core.ActivityState
import kotlin.math.abs
import kotlin.math.sqrt

class ActivityRecognitionHelper(
    context: Context,
    private val onActivityChanged: ((ActivityState) -> Unit)? = null
) {
    private val appContext = context.applicationContext
    private val activityClient by lazy { ActivityRecognition.getClient(appContext) }

    @Volatile
    private var currentActivityState: ActivityState = ActivityState.UNKNOWN

    @Volatile
    private var currentConfidence: Float = 0f

    @Volatile
    private var lastChangedAtMillis: Long = 0L

    @Volatile
    private var googleLastUpdateAtMillis: Long = 0L

    @Volatile
    private var currentSource: ActivitySource = ActivitySource.UNKNOWN

    @Volatile
    private var started = false

    @Volatile
    private var receiverRegistered = false

    private val activityUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || !ActivityRecognitionResult.hasResult(intent)) return
            val result = ActivityRecognitionResult.extractResult(intent) ?: return
            val best = result.probableActivities.maxByOrNull { it.confidence } ?: return
            val mapped = mapDetectedActivity(best.type)
            val confidence = (best.confidence / 100f).coerceIn(0f, 1f)
            applyState(mapped, confidence, ActivitySource.GOOGLE, System.currentTimeMillis())
        }
    }

    private val updatePendingIntent: PendingIntent by lazy {
        val intent = Intent(ACTION_GOOGLE_ACTIVITY_UPDATES).setPackage(appContext.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        PendingIntent.getBroadcast(appContext, 0, intent, flags)
    }

    fun start() {
        if (started) return
        registerActivityReceiver()
        requestGoogleActivityUpdates()
        started = true
    }

    fun stop() {
        if (!started) return
        if (hasActivityRecognitionPermission()) {
            try {
                removeGoogleActivityUpdates()
            } catch (securityException: SecurityException) {
                Log.w(TAG, "Permission lost while removing activity updates.", securityException)
            }
        }
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(activityUpdateReceiver) }
            receiverRegistered = false
        }
        started = false
    }

    fun getCurrentActivityState(): ActivityState = currentActivityState

    fun getCurrentConfidence(): Float = currentConfidence

    fun getCurrentSource(): String = currentSource.name

    fun updateFromSnapshot(snapshot: SensorSnapshot): ActivityState {
        val now = System.currentTimeMillis()
        if (!isGoogleSignalFresh(now)) {
            val fallback = inferFromSensors(snapshot)
            applyState(
                nextState = fallback.first,
                confidence = fallback.second,
                source = ActivitySource.HEURISTIC,
                now = now
            )
        }
        return currentActivityState
    }

    private fun registerActivityReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(ACTION_GOOGLE_ACTIVITY_UPDATES)
        ContextCompat.registerReceiver(
            appContext,
            activityUpdateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiverRegistered = true
    }

    @SuppressLint("MissingPermission")
    private fun requestGoogleActivityUpdates() {
        if (!hasActivityRecognitionPermission()) {
            Log.i(TAG, "Activity recognition permission missing, using heuristic fallback.")
            return
        }
        try {
            activityClient.requestActivityUpdates(
                GOOGLE_UPDATE_INTERVAL_MS,
                updatePendingIntent
            ).addOnFailureListener { error ->
                Log.w(TAG, "Google activity updates unavailable, fallback active.", error)
            }
        } catch (securityException: SecurityException) {
            Log.w(TAG, "Missing permission for Google activity updates.", securityException)
        }
    }

    @SuppressLint("MissingPermission")
    private fun removeGoogleActivityUpdates() {
        activityClient.removeActivityUpdates(updatePendingIntent)
            .addOnFailureListener { error ->
                Log.w(TAG, "Failed to remove Google activity updates.", error)
            }
    }

    private fun hasActivityRecognitionPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isGoogleSignalFresh(now: Long): Boolean {
        return currentSource == ActivitySource.GOOGLE &&
            now - googleLastUpdateAtMillis <= GOOGLE_STALE_AFTER_MS
    }

    private fun inferFromSensors(snapshot: SensorSnapshot): Pair<ActivityState, Float> {
        val accelMagnitude = magnitude(snapshot.ax, snapshot.ay, snapshot.az)
        val gyroMagnitude = magnitude(snapshot.gx, snapshot.gy, snapshot.gz)
        val linearAccel = abs(accelMagnitude - GRAVITY)
        val nextState = when {
            linearAccel < 0.8f && gyroMagnitude < 0.3f -> ActivityState.STILL
            linearAccel < 2.0f -> ActivityState.WALKING
            linearAccel < 4.2f -> ActivityState.RUNNING
            else -> ActivityState.IN_VEHICLE
        }
        val confidence = when (nextState) {
            ActivityState.STILL -> 0.68f
            ActivityState.WALKING -> 0.64f
            ActivityState.RUNNING -> 0.62f
            ActivityState.IN_VEHICLE -> 0.58f
            ActivityState.UNKNOWN -> 0.5f
        }
        return nextState to confidence
    }

    private fun applyState(
        nextState: ActivityState,
        confidence: Float,
        source: ActivitySource,
        now: Long
    ) {
        val stateChanged = nextState != currentActivityState
        if (stateChanged && now - lastChangedAtMillis >= MIN_CHANGE_GAP_MS) {
            currentActivityState = nextState
            lastChangedAtMillis = now
            onActivityChanged?.invoke(nextState)
        } else if (!stateChanged) {
            currentActivityState = nextState
        }

        currentConfidence = confidence.coerceIn(0f, 1f)
        currentSource = source
        if (source == ActivitySource.GOOGLE) {
            googleLastUpdateAtMillis = now
        }
    }

    private fun mapDetectedActivity(type: Int): ActivityState {
        return when (type) {
            DetectedActivity.WALKING -> ActivityState.WALKING
            DetectedActivity.ON_FOOT -> ActivityState.WALKING
            DetectedActivity.RUNNING -> ActivityState.RUNNING
            DetectedActivity.IN_VEHICLE -> ActivityState.IN_VEHICLE
            DetectedActivity.ON_BICYCLE -> ActivityState.RUNNING
            DetectedActivity.STILL -> ActivityState.STILL
            else -> ActivityState.UNKNOWN
        }
    }

    private fun magnitude(x: Float, y: Float, z: Float): Float {
        return sqrt((x * x + y * y + z * z).toDouble()).toFloat()
    }

    private enum class ActivitySource {
        GOOGLE,
        HEURISTIC,
        UNKNOWN
    }

    companion object {
        private const val TAG = "ActivityRecognition"
        private const val ACTION_GOOGLE_ACTIVITY_UPDATES =
            "com.notifsense.sensors.ACTION_GOOGLE_ACTIVITY_UPDATES"
        private const val GOOGLE_UPDATE_INTERVAL_MS = 3_000L
        private const val GOOGLE_STALE_AFTER_MS = 12_000L
        private const val GRAVITY = 9.81f
        private const val MIN_CHANGE_GAP_MS = 1_500L
    }
}
