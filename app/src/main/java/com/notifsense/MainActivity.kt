package com.notifsense

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.content.ContextCompat
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.notifsense.core.AIMode
import com.notifsense.core.AIModeEvaluator
import com.notifsense.core.AppStats
import com.notifsense.core.AppStatsEngine
import com.notifsense.core.BatteryMonitor
import com.notifsense.core.ContextEngine
import com.notifsense.core.ContextPrediction
import com.notifsense.core.DailySummary
import com.notifsense.core.DailySummaryEngine
import com.notifsense.core.DecisionStabilityEngine
import com.notifsense.core.FailSafe
import com.notifsense.core.FocusScoreEngine
import com.notifsense.core.FocusScoreResult
import com.notifsense.core.PersonalizationEngine
import com.notifsense.core.PytorchInference
import com.notifsense.core.SafetyGuard
import com.notifsense.core.Suggestion
import com.notifsense.core.SuggestionEngine
import com.notifsense.core.SystemPerformanceMonitor
import com.notifsense.core.WeeklyReport
import com.notifsense.core.WeeklyReportEngine
import com.notifsense.data.AppDatabase
import com.notifsense.data.SettingsDataStore
import com.notifsense.data.entity.ContextEvent
import com.notifsense.llm.LlamaRuntime
import com.notifsense.llm.ModelInstaller
import com.notifsense.logging.DebugReportExporter
import com.notifsense.logging.DecisionTraceLogger
import com.notifsense.notifications.NotificationDecisionEngine
import com.notifsense.notifications.NotificationData
import com.notifsense.service.NotifSenseForegroundService
import com.notifsense.sensors.SensorCollector
import com.notifsense.ui.app.AppDetailScreen
import com.notifsense.ui.app.AppIntelligenceScreen
import com.notifsense.ui.components.AppLogoMark
import com.notifsense.ui.decision.DecisionDetailScreen
import com.notifsense.ui.focus.FocusScreen
import com.notifsense.ui.report.WeeklyReportScreen
import com.notifsense.ui.summary.DailySummaryScreen
import com.notifsense.ui.timeline.ContextTimelineScreen
import com.notifsense.ui.theme.NotifsenseTheme
import com.notifsense.utils.NotificationChannels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var sensorCollector: SensorCollector
    private lateinit var contextEngine: ContextEngine
    private var inferenceActive by mutableStateOf(false)
    private var runOnBootEnabled by mutableStateOf(false)
    private var llmReasoningEnabled by mutableStateOf(false)
    private var selectedAiMode by mutableStateOf(AIMode.FULL)
    private var benchmarkModeEnabled by mutableStateOf(false)
    private var benchmarkIncludeLlm by mutableStateOf(false)
    private var privacyModeEnabled by mutableStateOf(true)
    private var activityRecognitionPermissionGranted by mutableStateOf(true)
    private var llmCooldownUntilMs by mutableStateOf<Long?>(null)
    private var llmPermanentlyDisabled by mutableStateOf(false)
    private var benchmarkJob: Job? = null
    private var mainWatchdogJob: Job? = null
    private val activityRecognitionPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        activityRecognitionPermissionGranted = granted
        Toast.makeText(
            this,
            if (granted) {
                "Activity recognition enabled."
            } else {
                "Activity recognition denied. Sensor fallback will be used."
            },
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationChannels.ensureForegroundChannel(this)
        PersonalizationEngine.initialize(applicationContext)
        DecisionTraceLogger.initialize(applicationContext)
        SettingsDataStore.initialize(applicationContext)
        SystemPerformanceMonitor.initialize(applicationContext)
        NotificationDecisionEngine.initialize(applicationContext)
        if (isDebugBuild()) {
            configureDebugGuards()
            startMainThreadWatchdog()
        }

        val pytorchInference = PytorchInference(applicationContext)
        contextEngine = ContextEngine(pytorchInference)
        sensorCollector = SensorCollector(applicationContext)
        activityRecognitionPermissionGranted = isActivityRecognitionPermissionGranted()
        runOnBootEnabled = preferences().getBoolean(NotifSenseForegroundService.KEY_RUN_ON_BOOT, false)
        lifecycleScope.launch {
            SettingsDataStore.settingsFlow.collectLatest { settings ->
                llmReasoningEnabled = settings.llmReasoningEnabled
                selectedAiMode = settings.aiMode
                benchmarkModeEnabled = settings.benchmarkModeEnabled
                benchmarkIncludeLlm = settings.benchmarkIncludeLlm
                privacyModeEnabled = settings.privacyModeEnabled
                llmCooldownUntilMs = settings.llmCooldownUntilMs
                llmPermanentlyDisabled = settings.llmPermanentlyDisabled
                AIModeEvaluator.setMode(settings.aiMode)
                if (settings.benchmarkModeEnabled && benchmarkJob?.isActive != true) {
                    startBenchmark(settings.benchmarkIncludeLlm)
                }
            }
        }

        setContent {
            NotifsenseTheme(darkTheme = true, dynamicColor = false) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    NotifSenseScreen(
                        isInferenceActive = inferenceActive,
                        onInferenceTick = ::runInferenceTick,
                        onTemporalSmoothingToggle = contextEngine::setTemporalSmoothingEnabled,
                        runOnBootEnabled = runOnBootEnabled,
                        onRunOnBootChanged = ::updateRunOnBootPreference,
                        llmReasoningEnabled = llmReasoningEnabled,
                        onLlmReasoningChanged = ::updateLlmReasoningPreference,
                        currentAiMode = selectedAiMode,
                        onAiModeChanged = ::updateAiModePreference,
                        benchmarkModeEnabled = benchmarkModeEnabled,
                        onBenchmarkModeChanged = ::updateBenchmarkModePreference,
                        benchmarkIncludeLlm = benchmarkIncludeLlm,
                        onBenchmarkIncludeLlmChanged = ::updateBenchmarkIncludeLlmPreference,
                        privacyModeEnabled = privacyModeEnabled,
                        onPrivacyModeChanged = ::updatePrivacyModePreference,
                        llmCooldownUntilMs = llmCooldownUntilMs,
                        llmPermanentlyDisabled = llmPermanentlyDisabled,
                        onEvaluationModeChanged = ::updateEvaluationMode,
                        onExportDebugReport = ::exportDebugReport,
                        onClearTraceLogs = DecisionTraceLogger::clearAll,
                        onStartNotifSense = ::startNotifSenseService,
                        onStopNotifSense = ::stopNotifSenseService,
                        onRequestNotificationAccess = ::openNotificationAccessSettings,
                        activityRecognitionPermissionGranted = activityRecognitionPermissionGranted,
                        onRequestActivityRecognitionPermission = ::requestActivityRecognitionPermission,
                        onResetPersonalization = PersonalizationEngine::resetPersonalization,
                        onRunDemoValidation = ::runDemoValidation
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sensorCollector.start()
        SystemPerformanceMonitor.startFrameDropMonitoring()
        inferenceActive = true
    }

    override fun onPause() {
        inferenceActive = false
        SystemPerformanceMonitor.stopFrameDropMonitoring()
        sensorCollector.stop()
        super.onPause()
    }

    override fun onDestroy() {
        benchmarkJob?.cancel()
        mainWatchdogJob?.cancel()
        super.onDestroy()
    }

    private fun openNotificationAccessSettings() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    private fun requestActivityRecognitionPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            activityRecognitionPermissionGranted = true
            return
        }
        if (isActivityRecognitionPermissionGranted()) {
            activityRecognitionPermissionGranted = true
            return
        }
        activityRecognitionPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
    }

    private fun isActivityRecognitionPermissionGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACTIVITY_RECOGNITION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private suspend fun runInferenceTick() {
        val snapshot = sensorCollector.latestSnapshot()
        withContext(Dispatchers.Default) {
            contextEngine.evaluate(
                snapshot = snapshot,
                deviceState = NotifSenseForegroundService.latestDeviceStateFlow.value,
                activityState = NotifSenseForegroundService.latestActivityStateFlow.value,
                activityConfidence = NotifSenseForegroundService.latestActivityConfidenceFlow.value,
                timestampMs = System.currentTimeMillis()
            )
        }
    }

    private fun startNotifSenseService() {
        NotifSenseForegroundService.start(this)
        Toast.makeText(this, "NotifSense service started.", Toast.LENGTH_SHORT).show()
    }

    private fun stopNotifSenseService() {
        NotifSenseForegroundService.stop(this)
        Toast.makeText(this, "NotifSense service stopped.", Toast.LENGTH_SHORT).show()
    }

    private fun updateRunOnBootPreference(enabled: Boolean) {
        runOnBootEnabled = enabled
        preferences().edit {
            putBoolean(NotifSenseForegroundService.KEY_RUN_ON_BOOT, enabled)
        }
    }

    private fun updateEvaluationMode(enabled: Boolean) {
        DecisionTraceLogger.setEvaluationMode(applicationContext, enabled)
    }

    private fun updateLlmReasoningPreference(enabled: Boolean) {
        if (enabled && !LlamaRuntime.isBackendSupported()) {
            llmReasoningEnabled = false
            Toast.makeText(
                this,
                "LLM backend is unavailable in this build.",
                Toast.LENGTH_SHORT
            ).show()
            lifecycleScope.launch {
                SettingsDataStore.setLlmReasoningEnabled(false)
            }
            return
        }
        llmReasoningEnabled = enabled
        lifecycleScope.launch {
            SettingsDataStore.setLlmReasoningEnabled(enabled)
            if (enabled) {
                FailSafe.resetAfterUserReenable()
            }
        }
    }

    private fun updateAiModePreference(mode: AIMode) {
        selectedAiMode = mode
        AIModeEvaluator.setMode(mode)
        SettingsDataStore.setAiModeAsync(mode)
    }

    private fun updateBenchmarkModePreference(enabled: Boolean) {
        benchmarkModeEnabled = enabled
        if (!enabled) {
            benchmarkJob?.cancel()
            SystemPerformanceMonitor.cancelBenchmark()
        }
        SettingsDataStore.setBenchmarkModeEnabledAsync(enabled)
    }

    private fun updateBenchmarkIncludeLlmPreference(enabled: Boolean) {
        benchmarkIncludeLlm = enabled
        SettingsDataStore.setBenchmarkIncludeLlmAsync(enabled)
    }

    private fun updatePrivacyModePreference(enabled: Boolean) {
        privacyModeEnabled = enabled
        SettingsDataStore.setPrivacyModeEnabledAsync(enabled)
    }

    private fun startBenchmark(includeLlm: Boolean) {
        benchmarkJob?.cancel()
        benchmarkJob = lifecycleScope.launch(Dispatchers.Default) {
            val shouldRunLlm = includeLlm &&
                llmReasoningEnabled &&
                ModelInstaller.isInstalled(applicationContext)
            SystemPerformanceMonitor.beginBenchmark(includeLlm = shouldRunLlm, durationSec = 60)

            repeat(60) { index ->
                val harStart = SystemClock.elapsedRealtime()
                runInferenceTick()
                val harLatency = (SystemClock.elapsedRealtime() - harStart).coerceAtLeast(0L)
                SystemPerformanceMonitor.recordBenchmarkHarSample(harLatency)
                SystemPerformanceMonitor.sampleSystem(applicationContext)

                if (shouldRunLlm && index % 10 == 0) {
                    runLlmBenchmarkPass()?.let { llmLatency ->
                        SystemPerformanceMonitor.recordBenchmarkLlmSample(llmLatency)
                    }
                }
                delay(1_000L)
            }
            SystemPerformanceMonitor.completeBenchmark()
            SystemPerformanceMonitor.persistLatestBenchmark(applicationContext)
            SettingsDataStore.setBenchmarkModeEnabled(false)
        }
    }

    private suspend fun runLlmBenchmarkPass(): Long? {
        if (!LlamaRuntime.init(applicationContext)) return null
        val prompt = buildString {
            appendLine("SYSTEM:")
            appendLine("You are a mobile notification assistant.")
            appendLine("Decision: ALLOW|DELAY|SUPPRESS")
            appendLine("Reason: short")
            appendLine("USER:")
            appendLine("context=STATIONARY battery=75 charging=false")
            appendLine("screenOn=true category=social importance=3")
            appendLine("ruleDecision=ALLOW")
        }.trim()

        val start = SystemClock.elapsedRealtime()
        val response = LlamaRuntime.generate(prompt = prompt, maxTokens = 16, stop = "\n")
        val latency = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0L)
        return if (response.isNullOrBlank()) null else latency
    }

    private fun exportDebugReport() {
        lifecycleScope.launch {
            val file = DebugReportExporter.exportPerformanceReport(
                applicationContext,
                recentLimit = 50
            )
            DebugReportExporter.shareReport(this@MainActivity, file)
        }
    }

    private fun runDemoValidation() {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val now = System.currentTimeMillis()
                    val samples = listOf(
                        NotificationData(
                            packageName = "com.instagram.android",
                            category = "social",
                            importance = NotificationManager.IMPORTANCE_DEFAULT,
                            isOngoing = false,
                            timestamp = now - 120_000L,
                            channelId = "social"
                        ),
                        NotificationData(
                            packageName = "com.google.android.calendar",
                            category = "event",
                            importance = NotificationManager.IMPORTANCE_HIGH,
                            isOngoing = false,
                            timestamp = now - 90_000L,
                            channelId = "calendar"
                        ),
                        NotificationData(
                            packageName = "com.google.android.gm",
                            category = "email",
                            importance = NotificationManager.IMPORTANCE_LOW,
                            isOngoing = false,
                            timestamp = now - 60_000L,
                            channelId = "email"
                        )
                    )
                    samples.forEach { sample ->
                        NotificationDecisionEngine.evaluate(sample)
                    }
                    val recentEvents = AppDatabase.getInstance(applicationContext)
                        .contextEventDao()
                        .getRecent(10)
                    "Demo check complete: ${samples.size} mock decisions processed, ${recentEvents.size} timeline events available."
                }.getOrElse { throwable ->
                    "Demo check failed: ${throwable.javaClass.simpleName}"
                }
            }
            Toast.makeText(this@MainActivity, result, Toast.LENGTH_LONG).show()
        }
    }

    private fun preferences() = getSharedPreferences(
        NotifSenseForegroundService.PREF_NAME,
        Context.MODE_PRIVATE
    )

    private fun configureDebugGuards() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .penaltyLog()
                .build()
        )
    }

    private fun startMainThreadWatchdog() {
        val handler = Handler(Looper.getMainLooper())
        mainWatchdogJob?.cancel()
        mainWatchdogJob = lifecycleScope.launch(Dispatchers.Default) {
            var lastMainAck = SystemClock.elapsedRealtime()
            while (true) {
                val pingAt = SystemClock.elapsedRealtime()
                handler.post {
                    lastMainAck = SystemClock.elapsedRealtime()
                }
                delay(2_000L)
                if (lastMainAck < pingAt) {
                    android.util.Log.w(
                        "MainThreadWatchdog",
                        "Main thread appears blocked for >2s."
                    )
                }
            }
        }
    }

    private fun isDebugBuild(): Boolean {
        return (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
}

@Composable
private fun NotifSenseScreen(
    isInferenceActive: Boolean,
    onInferenceTick: suspend () -> Unit,
    onTemporalSmoothingToggle: (Boolean) -> Unit,
    runOnBootEnabled: Boolean,
    onRunOnBootChanged: (Boolean) -> Unit,
    llmReasoningEnabled: Boolean,
    onLlmReasoningChanged: (Boolean) -> Unit,
    currentAiMode: AIMode,
    onAiModeChanged: (AIMode) -> Unit,
    benchmarkModeEnabled: Boolean,
    onBenchmarkModeChanged: (Boolean) -> Unit,
    benchmarkIncludeLlm: Boolean,
    onBenchmarkIncludeLlmChanged: (Boolean) -> Unit,
    privacyModeEnabled: Boolean,
    onPrivacyModeChanged: (Boolean) -> Unit,
    llmCooldownUntilMs: Long?,
    llmPermanentlyDisabled: Boolean,
    onEvaluationModeChanged: (Boolean) -> Unit,
    onExportDebugReport: () -> Unit,
    onClearTraceLogs: () -> Unit,
    onStartNotifSense: () -> Unit,
    onStopNotifSense: () -> Unit,
    onRequestNotificationAccess: () -> Unit,
    activityRecognitionPermissionGranted: Boolean,
    onRequestActivityRecognitionPermission: () -> Unit,
    onResetPersonalization: () -> Unit,
    onRunDemoValidation: () -> Unit
) {
    val appContext = LocalContext.current.applicationContext
    val coroutineScope = rememberCoroutineScope()
    val isServiceRunning by NotifSenseForegroundService.isRunningFlow.collectAsState()
    var selectedScreen by remember { mutableStateOf(HomeScreen.INSIGHTS) }
    var llmInstalled by remember { mutableStateOf(ModelInstaller.isInstalled(appContext)) }
    var llmBackendAvailable by remember { mutableStateOf(LlamaRuntime.isBackendSupported()) }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val installed = ModelInstaller.installFromUri(appContext, uri)
            llmInstalled = ModelInstaller.isInstalled(appContext)
            Toast.makeText(
                appContext,
                if (installed) "LLM model installed." else "Model install failed. Select a valid .gguf file from Downloads.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
    LaunchedEffect(isInferenceActive, isServiceRunning) {
        if (!isInferenceActive || isServiceRunning) return@LaunchedEffect
        while (true) {
            onInferenceTick()
            delay(2_000)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            SafetyGuard.refresh(appContext)
            llmInstalled = ModelInstaller.isInstalled(appContext)
            llmBackendAvailable = LlamaRuntime.isBackendSupported()
            delay(5_000L)
        }
    }

    val currentContext by ContextEngine.latestContextFlow.collectAsState()
    val temporalSmoothingEnabled by ContextEngine.temporalSmoothingEnabledFlow.collectAsState()
    val latestConfidence by ContextEngine.latestConfidenceFlow.collectAsState()
    val evaluationModeEnabled by DecisionTraceLogger.evaluationModeFlow.collectAsState()
    val safetyStatus by SafetyGuard.statusFlow.collectAsState()
    val insightsScrollState = rememberScrollState()
    var timelineEvents by remember { mutableStateOf<List<ContextEvent>>(emptyList()) }
    var currentRoute by remember { mutableStateOf(ROUTE_TIMELINE) }
    var insightsRoute by remember { mutableStateOf(ROUTE_INSIGHTS) }
    var appRoute by remember { mutableStateOf(ROUTE_APPS) }
    var dailySummary by remember {
        mutableStateOf(
            DailySummary(
                total = 0,
                allowCount = 0,
                delayCount = 0,
                suppressCount = 0,
                suppressRate = 0f,
                mostFrequentApp = null,
                busiestHour = null,
                summaryText = "No data yet."
            )
        )
    }
    var focusScore by remember {
        mutableStateOf(
            FocusScoreResult(
                score = 100,
                interruptionsPerHour = 0f,
                nightInterruptions = 0,
                activeContextSuppressions = 0,
                explanation = "No data yet."
            )
        )
    }
    var summaryRefreshNonce by remember { mutableIntStateOf(0) }
    var decisionStabilityText by remember { mutableStateOf("No recent decisions yet.") }
    var appStats by remember { mutableStateOf<List<AppStats>>(emptyList()) }
    var mostDistractingApps by remember { mutableStateOf<List<AppStats>>(emptyList()) }
    var weeklyReport by remember { mutableStateOf<WeeklyReport?>(null) }
    var weeklySuggestions by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    var weeklyReportLoading by remember { mutableStateOf(false) }
    var weeklyRefreshNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(selectedScreen) {
        when (selectedScreen) {
            HomeScreen.TIMELINE -> {
                timelineEvents = withContext(Dispatchers.IO) {
                    AppDatabase.getInstance(appContext).contextEventDao().getRecent(300)
                }
            }
            else -> Unit
        }
    }
    LaunchedEffect(selectedScreen, summaryRefreshNonce) {
        if (selectedScreen != HomeScreen.INSIGHTS) return@LaunchedEffect
        DailySummaryEngine.summaryFlow(appContext).collectLatest { summary ->
            dailySummary = summary
        }
    }
    LaunchedEffect(selectedScreen, summaryRefreshNonce) {
        if (selectedScreen != HomeScreen.INSIGHTS) return@LaunchedEffect
        DecisionStabilityEngine.statsFlow(appContext).collectLatest { stats ->
            decisionStabilityText = stats.summaryText
        }
    }
    LaunchedEffect(selectedScreen) {
        if (selectedScreen != HomeScreen.INSIGHTS) return@LaunchedEffect
        FocusScoreEngine.todayScoreFlow(appContext).collectLatest { result ->
            focusScore = result
        }
    }
    LaunchedEffect(selectedScreen) {
        if (selectedScreen != HomeScreen.APPS) return@LaunchedEffect
        AppStatsEngine.appStatsFlow(appContext).collectLatest { stats ->
            appStats = stats
            mostDistractingApps = AppStatsEngine.rankMostDistracting(stats)
        }
    }
    LaunchedEffect(selectedScreen, insightsRoute, weeklyRefreshNonce) {
        if (selectedScreen != HomeScreen.INSIGHTS || insightsRoute != ROUTE_WEEKLY_REPORT) {
            return@LaunchedEffect
        }
        weeklyReportLoading = true
        runCatching {
            val report = WeeklyReportEngine.generateWeeklyReport(appContext)
            val suggestions = SuggestionEngine.generateSuggestions(appContext, report)
            weeklyReport = report
            weeklySuggestions = suggestions
        }.onFailure {
            weeklySuggestions = emptyList()
        }
        weeklyReportLoading = false
    }
    val screenTitle = when (selectedScreen) {
        HomeScreen.TIMELINE -> "Timeline"
        HomeScreen.INSIGHTS -> if (insightsRoute == ROUTE_WEEKLY_REPORT) "Weekly Report" else "Dashboard"
        HomeScreen.APPS -> "App Intelligence"
        HomeScreen.SETTINGS -> "Settings"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.06f)
                    )
                )
            )
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.1f)
                            )
                        )
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppLogoMark(size = 28.dp)
                    Column {
                        Text(
                            text = "NotifSense",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = screenTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        selectedScreen = if (selectedScreen == HomeScreen.SETTINGS) {
                            HomeScreen.INSIGHTS
                        } else {
                            HomeScreen.SETTINGS
                        }
                    },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = null
                        )
                        Text(if (selectedScreen == HomeScreen.SETTINGS) "Back" else "Settings")
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            when (selectedScreen) {
            HomeScreen.SETTINGS -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    brush = Brush.linearGradient(
                                        colors = listOf(
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                                        )
                                    )
                                )
                                .padding(14.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Insights,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Text("System Status", style = MaterialTheme.typography.titleMedium)
                                }
                                Text(
                                    text = "Service ${if (isServiceRunning) "Active" else "Inactive"} • Context ${currentContext.toUiLabel()} • Confidence ${(latestConfidence * 100f).toInt()}%",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (safetyStatus.reasons.isNotEmpty()) {
                                    Text(
                                        text = safetyStatus.reasons.joinToString(" "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFF59E0B)
                                    )
                                }
                                if (!llmBackendAvailable) {
                                    Text(
                                        text = "Native llama backend not linked in this build. LLM reasoning remains off.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFF59E0B)
                                    )
                                }
                            }
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Settings,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("Core Settings", style = MaterialTheme.typography.titleMedium)
                            }
                            SettingToggleRow(
                                label = "Temporal smoothing",
                                checked = temporalSmoothingEnabled,
                                onCheckedChange = onTemporalSmoothingToggle,
                                icon = Icons.Filled.Settings
                            )
                            SettingToggleRow(
                                label = "Run on boot",
                                checked = runOnBootEnabled,
                                onCheckedChange = onRunOnBootChanged,
                                icon = Icons.Filled.Update
                            )
                            SettingToggleRow(
                                label = "LLM reasoning",
                                checked = llmReasoningEnabled,
                                onCheckedChange = onLlmReasoningChanged,
                                icon = Icons.Filled.SmartToy,
                                enabled = llmBackendAvailable
                            )
                            SettingToggleRow(
                                label = "Privacy mode",
                                checked = privacyModeEnabled,
                                onCheckedChange = onPrivacyModeChanged,
                                icon = Icons.Filled.Shield
                            )
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("AI Mode", style = MaterialTheme.typography.titleMedium)
                            }
                            AIMode.entries.forEach { mode ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(text = mode.uiLabel)
                                    RadioButton(
                                        selected = currentAiMode == mode,
                                        onClick = { onAiModeChanged(mode) }
                                    )
                                }
                            }
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Restore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
                            }
                            SettingToggleRow(
                                label = "Benchmark mode",
                                checked = benchmarkModeEnabled,
                                onCheckedChange = onBenchmarkModeChanged,
                                icon = Icons.Filled.Insights
                            )
                            SettingToggleRow(
                                label = "Benchmark LLM passes",
                                checked = benchmarkIncludeLlm,
                                onCheckedChange = onBenchmarkIncludeLlmChanged,
                                icon = Icons.Filled.SmartToy
                            )
                            SettingToggleRow(
                                label = "Evaluation traces",
                                checked = evaluationModeEnabled,
                                onCheckedChange = onEvaluationModeChanged,
                                icon = Icons.Filled.Timeline
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onClearTraceLogs,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Clear Logs") }
                                OutlinedButton(
                                    onClick = onResetPersonalization,
                                    modifier = Modifier.weight(1f)
                                ) { Text("Reset Personalization") }
                            }
                            Button(
                                onClick = onRunDemoValidation,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Run Demo Validation")
                            }
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SmartToy,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("LLM Model", style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                text = if (llmBackendAvailable) {
                                    "Backend: available"
                                } else {
                                    "Backend: unavailable in this build"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (llmInstalled) "Installed" else "Not installed",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Select any .gguf model (recommended: tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = ModelInstaller.getModelPath(appContext),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Quick Import checks app internal, app external, and Downloads for .gguf.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Best path for adb push: /sdcard/Android/data/com.notifsense/files/Download/",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        modelPickerLauncher.launch(
                                            "*/*"
                                        )
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Install")
                                }
                                OutlinedButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            val imported = ModelInstaller.installFromCommonPaths(appContext)
                                            llmInstalled = ModelInstaller.isInstalled(appContext)
                                            Toast.makeText(
                                                appContext,
                                                if (imported) {
                                                    "LLM model imported."
                                                } else {
                                                    "Quick Import could not auto-locate model. Opening picker..."
                                                },
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            if (!imported) {
                                                modelPickerLauncher.launch(
                                                    "*/*"
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Quick Import")
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        coroutineScope.launch {
                                            val removed = ModelInstaller.remove(appContext)
                                            llmInstalled = ModelInstaller.isInstalled(appContext)
                                            Toast.makeText(
                                                appContext,
                                                if (removed) "LLM model removed." else "No model removed.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Remove")
                                }
                            }
                            if (llmPermanentlyDisabled) {
                                Text(
                                    text = "Fail-safe disabled LLM. Re-enable from settings if needed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFF59E0B)
                                )
                            }
                        }
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text("Actions", style = MaterialTheme.typography.titleMedium)
                            }
                            Button(onClick = onRequestNotificationAccess, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(imageVector = Icons.Filled.Notifications, contentDescription = null)
                                    Text("Notification Access")
                                }
                            }
                            OutlinedButton(
                                onClick = onRequestActivityRecognitionPermission,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(imageVector = Icons.Filled.Timeline, contentDescription = null)
                                    Text(
                                        if (activityRecognitionPermissionGranted) {
                                            "Activity Recognition Granted"
                                        } else {
                                            "Grant Activity Recognition"
                                        }
                                    )
                                }
                            }
                            Button(onClick = onStartNotifSense, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(imageVector = Icons.Filled.PlayArrow, contentDescription = null)
                                    Text("Start NotifSense")
                                }
                            }
                            OutlinedButton(onClick = onStopNotifSense, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(imageVector = Icons.Filled.Stop, contentDescription = null)
                                    Text("Stop NotifSense")
                                }
                            }
                            OutlinedButton(onClick = onExportDebugReport, modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(imageVector = Icons.Filled.IosShare, contentDescription = null)
                                    Text("Export Report")
                                }
                            }
                        }
                    }
                }
            }

            HomeScreen.TIMELINE -> {
                if (currentRoute.startsWith(ROUTE_DECISION_DETAIL_PREFIX)) {
                    val eventId = currentRoute
                        .removePrefix(ROUTE_DECISION_DETAIL_PREFIX)
                        .toLongOrNull()
                    if (eventId == null) {
                        Text(text = "Invalid decision detail route.")
                    } else {
                        DecisionDetailScreen(
                            eventId = eventId,
                            onBack = { currentRoute = ROUTE_TIMELINE }
                        )
                    }
                } else {
                    ContextTimelineScreen(
                        events = timelineEvents,
                        onEventClick = { eventId ->
                            currentRoute = "$ROUTE_DECISION_DETAIL_PREFIX$eventId"
                        }
                    )
                }
            }

            HomeScreen.INSIGHTS -> {
                if (insightsRoute == ROUTE_WEEKLY_REPORT) {
                    WeeklyReportScreen(
                        report = weeklyReport,
                        suggestions = weeklySuggestions,
                        loading = weeklyReportLoading,
                        onBack = { insightsRoute = ROUTE_INSIGHTS },
                        onRefresh = { weeklyRefreshNonce += 1 },
                        onAcceptSuggestion = { suggestion ->
                            coroutineScope.launch {
                                SuggestionEngine.acceptSuggestion(suggestion)
                                weeklySuggestions = weeklySuggestions.filterNot { it.id == suggestion.id }
                            }
                        },
                        onDismissSuggestion = { suggestion ->
                            coroutineScope.launch {
                                SuggestionEngine.dismissSuggestion(suggestion)
                                weeklySuggestions = weeklySuggestions.filterNot { it.id == suggestion.id }
                            }
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(insightsScrollState),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    insightsRoute = ROUTE_WEEKLY_REPORT
                                    weeklyRefreshNonce += 1
                                },
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        brush = Brush.linearGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                                            )
                                        )
                                    )
                                    .padding(14.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Insights,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "Weekly AI Report",
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                    }
                                    Text(
                                        text = "Tap to view weekly insights and suggestions",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        DailySummaryScreen(
                            summary = dailySummary,
                            onRefresh = { summaryRefreshNonce += 1 },
                            decisionStabilityText = decisionStabilityText
                        )
                        FocusScreen(result = focusScore)
                    }
                }
            }

            HomeScreen.APPS -> {
                if (appRoute.startsWith(ROUTE_APP_DETAIL_PREFIX)) {
                    val appPackage = Uri.decode(appRoute.removePrefix(ROUTE_APP_DETAIL_PREFIX))
                    if (appPackage.isBlank()) {
                        Text(text = "Invalid app detail route.")
                    } else {
                        AppDetailScreen(
                            appPackage = appPackage,
                            onBack = { appRoute = ROUTE_APPS }
                        )
                    }
                } else {
                    AppIntelligenceScreen(
                        appStats = appStats,
                        mostDistractingApps = mostDistractingApps,
                        onAppClick = { appPackage ->
                            appRoute = "$ROUTE_APP_DETAIL_PREFIX${Uri.encode(appPackage)}"
                        }
                    )
                }
            }

        }
        }

        NavigationBar(
            modifier = Modifier.fillMaxWidth(),
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
        ) {
            NavigationBarItem(
                selected = selectedScreen == HomeScreen.TIMELINE,
                onClick = {
                    selectedScreen = HomeScreen.TIMELINE
                    currentRoute = ROUTE_TIMELINE
                },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Timeline,
                        contentDescription = "Timeline"
                    )
                },
                label = { Text(text = "Timeline") }
            )
            NavigationBarItem(
                selected = selectedScreen == HomeScreen.INSIGHTS,
                onClick = {
                    selectedScreen = HomeScreen.INSIGHTS
                    insightsRoute = ROUTE_INSIGHTS
                },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Insights,
                        contentDescription = "Insights"
                    )
                },
                label = { Text(text = "Insights") }
            )
            NavigationBarItem(
                selected = selectedScreen == HomeScreen.APPS,
                onClick = {
                    selectedScreen = HomeScreen.APPS
                    appRoute = ROUTE_APPS
                },
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Apps,
                        contentDescription = "Apps"
                    )
                },
                label = { Text(text = "Apps") }
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = if (enabled) onCheckedChange else null
        )
    }
}

private enum class HomeScreen {
    TIMELINE,
    INSIGHTS,
    APPS,
    SETTINGS
}

private const val ROUTE_TIMELINE = "timeline"
private const val ROUTE_DECISION_DETAIL_PREFIX = "decisionDetail/"
private const val ROUTE_INSIGHTS = "insights"
private const val ROUTE_WEEKLY_REPORT = "weeklyReport"
private const val ROUTE_APPS = "apps"
private const val ROUTE_APP_DETAIL_PREFIX = "appDetail/"

private fun ContextPrediction.toUiLabel(): String {
    return when (this) {
        ContextPrediction.IN_MEETING -> "InMeeting"
        ContextPrediction.SLEEPING -> "Sleeping"
        ContextPrediction.WALKING -> "Walking"
        ContextPrediction.STATIONARY -> "Stationary"
        else -> name.lowercase()
            .split("_")
            .joinToString(separator = "") { part ->
                part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
    }
}
