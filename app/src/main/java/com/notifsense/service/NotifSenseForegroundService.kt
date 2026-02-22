package com.notifsense.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.notifsense.core.ActivityState
import com.notifsense.core.AdaptiveScheduler
import com.notifsense.core.AIMode
import com.notifsense.core.BatteryMonitor
import com.notifsense.core.AppCoroutineScopes
import com.notifsense.core.ContextEngine
import com.notifsense.core.DeviceState
import com.notifsense.core.EventBus
import com.notifsense.core.NotifSenseEventType
import com.notifsense.core.PersonalizationEngine
import com.notifsense.core.PytorchInference
import com.notifsense.core.SafetyGuard
import com.notifsense.core.SchedulerDecision
import com.notifsense.core.SystemPerformanceMonitor
import com.notifsense.data.SettingsDataStore
import com.notifsense.llm.LlamaRuntime
import com.notifsense.logging.DecisionTraceLogger
import com.notifsense.sensors.ActivityRecognitionHelper
import com.notifsense.sensors.DeviceStateCollector
import com.notifsense.sensors.SensorCollector
import com.notifsense.utils.NotificationChannels
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NotifSenseForegroundService : Service() {
    private lateinit var serviceScope: kotlinx.coroutines.CoroutineScope
    private val inferenceMutex = Mutex()

    private lateinit var contextEngine: ContextEngine
    private lateinit var sensorCollector: SensorCollector
    private lateinit var activityRecognitionHelper: ActivityRecognitionHelper
    private lateinit var deviceStateCollector: DeviceStateCollector
    private val adaptiveScheduler = AdaptiveScheduler()

    @Volatile
    private var latestDeviceState: DeviceState = DeviceState()

    @Volatile
    private var latestActivityState: ActivityState = ActivityState.UNKNOWN

    @Volatile
    private var latestActivityConfidence: Float = 0f

    private var adaptiveLoopJob: Job? = null
    private var eventJob: Job? = null
    private var isForegroundStarted = false

    override fun onCreate() {
        super.onCreate()
        serviceScope = AppCoroutineScopes.serviceScope(SCOPE_KEY)
        PersonalizationEngine.initialize(applicationContext)
        DecisionTraceLogger.initialize(applicationContext)
        SettingsDataStore.initialize(applicationContext)
        SystemPerformanceMonitor.initialize(applicationContext)

        contextEngine = ContextEngine(PytorchInference(applicationContext))
        activityRecognitionHelper = ActivityRecognitionHelper(applicationContext) { state ->
            latestActivityState = state
            _latestActivityStateFlow.value = state
            EventBus.publish(NotifSenseEventType.ACTIVITY_CHANGED)
        }
        sensorCollector = SensorCollector(applicationContext) { snapshot ->
            activityRecognitionHelper.updateFromSnapshot(snapshot)
            val confidence = activityRecognitionHelper.getCurrentConfidence().coerceIn(0f, 1f)
            latestActivityConfidence = confidence
            _latestActivityConfidenceFlow.value = confidence
        }
        deviceStateCollector = DeviceStateCollector(applicationContext) { state ->
            handleDeviceStateChanged(state)
        }

        activityRecognitionHelper.start()
        sensorCollector.start()
        deviceStateCollector.start()
        startEventLoop()
        startAdaptiveLoop()

        _isRunningFlow.value = true
        Log.i(TAG, "Foreground service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> startForegroundIfNeeded()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        adaptiveLoopJob?.cancel()
        eventJob?.cancel()
        sensorCollector.stop()
        activityRecognitionHelper.stop()
        deviceStateCollector.stop()
        AppCoroutineScopes.applicationScope.launch {
            LlamaRuntime.free()
        }
        AppCoroutineScopes.cancelServiceScope(SCOPE_KEY)

        _isRunningFlow.value = false
        _schedulerDecisionFlow.value = SchedulerDecision(delayMillis = 2_000L, reason = "stopped")
        _latestDeviceStateFlow.value = DeviceState()
        _latestActivityStateFlow.value = ActivityState.UNKNOWN
        _latestActivityConfidenceFlow.value = 0f
        Log.i(TAG, "Foreground service destroyed")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundIfNeeded() {
        if (isForegroundStarted) return

        val notification = NotificationChannels.buildForegroundNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
        isForegroundStarted = true
    }

    private fun startAdaptiveLoop() {
        adaptiveLoopJob?.cancel()
        adaptiveLoopJob = serviceScope.launch {
            while (isActive) {
                val decision = adaptiveScheduler.getScheduleDecision(
                    deviceState = latestDeviceState,
                    activityState = latestActivityState
                )
                val safety = SafetyGuard.refresh(applicationContext)
                _schedulerDecisionFlow.value = decision
                SystemPerformanceMonitor.recordSchedulerInterval(decision.delayMillis)
                SystemPerformanceMonitor.sampleSystem(applicationContext)
                BatteryMonitor.sample(
                    context = applicationContext,
                    llmUsed = false,
                    mode = SettingsDataStore.currentSettings().aiMode
                )
                val degradedToRuleOnly = safety.degradeToRuleOnly
                if (degradedToRuleOnly) {
                    com.notifsense.core.AIModeEvaluator.setMode(AIMode.RULE_ONLY)
                }

                val nextDelay = if (safety.canRunHar) {
                    triggerInference("adaptive_loop")
                    decision.delayMillis
                } else {
                    Log.w(TAG, "Skipping HAR due to safety guard: ${safety.reasons.joinToString()}")
                    maxOf(decision.delayMillis, 10_000L)
                }
                delay(nextDelay)
            }
        }
    }

    private fun startEventLoop() {
        eventJob?.cancel()
        eventJob = serviceScope.launch {
            EventBus.events.collect { event ->
                when (event.type) {
                    NotifSenseEventType.NOTIFICATION_POSTED,
                    NotifSenseEventType.ACTIVITY_CHANGED,
                    NotifSenseEventType.SCREEN_ON,
                    NotifSenseEventType.SCREEN_OFF,
                    NotifSenseEventType.CHARGING_CHANGED -> {
                        val safety = SafetyGuard.refresh(applicationContext)
                        if (safety.canRunHar) {
                            triggerInference("event_${event.type.name.lowercase()}")
                        } else {
                            Log.w(
                                TAG,
                                "Skipping event HAR due to safety guard: ${safety.reasons.joinToString()}"
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun triggerInference(trigger: String) {
        inferenceMutex.withLock {
            val snapshot = sensorCollector.latestSnapshot()
            contextEngine.evaluate(
                snapshot = snapshot,
                deviceState = latestDeviceState,
                activityState = latestActivityState,
                activityConfidence = activityRecognitionHelper.getCurrentConfidence(),
                timestampMs = System.currentTimeMillis()
            )
            Log.d(TAG, "Inference triggered by $trigger")
        }
    }

    private fun handleDeviceStateChanged(newState: DeviceState) {
        val previous = latestDeviceState
        latestDeviceState = newState
        _latestDeviceStateFlow.value = newState

        if (previous.isScreenOn != newState.isScreenOn) {
            EventBus.publish(
                if (newState.isScreenOn) {
                    NotifSenseEventType.SCREEN_ON
                } else {
                    NotifSenseEventType.SCREEN_OFF
                }
            )
        }

        if (previous.isCharging != newState.isCharging) {
            EventBus.publish(NotifSenseEventType.CHARGING_CHANGED)
        }
    }

    companion object {
        private const val TAG = "NotifSenseService"
        private const val SCOPE_KEY = "notifsense_foreground_service"
        private const val FOREGROUND_NOTIFICATION_ID = 3001

        private const val ACTION_START = "com.notifsense.service.START"
        private const val ACTION_STOP = "com.notifsense.service.STOP"

        const val PREF_NAME = "notifsense_prefs"
        const val KEY_RUN_ON_BOOT = "run_on_boot"

        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        private val _schedulerDecisionFlow = MutableStateFlow(
            SchedulerDecision(delayMillis = 2_000L, reason = "base")
        )
        val schedulerDecisionFlow: StateFlow<SchedulerDecision> = _schedulerDecisionFlow.asStateFlow()

        private val _latestDeviceStateFlow = MutableStateFlow(DeviceState())
        val latestDeviceStateFlow: StateFlow<DeviceState> = _latestDeviceStateFlow.asStateFlow()

        private val _latestActivityStateFlow = MutableStateFlow(ActivityState.UNKNOWN)
        val latestActivityStateFlow: StateFlow<ActivityState> = _latestActivityStateFlow.asStateFlow()

        private val _latestActivityConfidenceFlow = MutableStateFlow(0f)
        val latestActivityConfidenceFlow: StateFlow<Float> =
            _latestActivityConfidenceFlow.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, NotifSenseForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, NotifSenseForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
