package com.notifsense.logging

import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.core.content.edit
import com.notifsense.core.ActivityState
import com.notifsense.core.ContextPrediction
import com.notifsense.core.DeviceState
import com.notifsense.data.SettingsDataStore
import com.notifsense.data.AppDatabase
import com.notifsense.notifications.NotificationDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DecisionTraceRecord(
    val timestamp: Long,
    val appPackage: String,
    val category: String,
    val importance: Int,
    val isOngoing: Boolean,
    val rawContextScores: List<Float>,
    val rawContextLabel: ContextPrediction,
    val smoothedContextLabel: ContextPrediction,
    val smoothedConfidence: Float,
    val ruleTriggered: String,
    val ruleDecision: NotificationDecision,
    val personalizationApplied: Boolean,
    val personalizationBiasScore: Float,
    val finalDecision: NotificationDecision,
    val explanation: String,
    val schedulerIntervalMillis: Long,
    val deviceState: DeviceState,
    val ringerMode: String,
    val activityState: ActivityState,
    val inferenceLatencyMs: Long,
    val smoothingLatencyMs: Long,
    val llmUsed: Boolean,
    val llmLatencyMs: Long,
    val llmDecision: String?,
    val llmReason: String?
)

data class DecisionTraceAggregate(
    val decisionCounts: Map<String, Int>,
    val topSuppressedApps: List<Pair<String, Int>>,
    val mostCommonContexts: List<Pair<String, Int>>,
    val averageConfidence: Float,
    val averageLatencyMs: Float
)

object DecisionTraceLogger {
    private const val PREF_NAME = "notifsense_prefs"
    private const val KEY_EVALUATION_MODE = "evaluation_mode"
    private const val DEFAULT_RECENT_LIMIT = 20

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var traceDao: DecisionTraceDao? = null

    private val _evaluationModeFlow = MutableStateFlow(false)
    val evaluationModeFlow: StateFlow<Boolean> = _evaluationModeFlow.asStateFlow()

    private val _recentTracesFlow = MutableStateFlow<List<DecisionTraceRecord>>(emptyList())
    val recentTracesFlow: StateFlow<List<DecisionTraceRecord>> = _recentTracesFlow.asStateFlow()

    fun initialize(context: Context) {
        if (appContext != null && traceDao != null) return

        synchronized(this) {
            if (appContext == null || traceDao == null) {
                val ctx = context.applicationContext
                appContext = ctx
                traceDao = AppDatabase.getInstance(ctx).decisionTraceDao()
                val enabled = preferences(ctx).getBoolean(KEY_EVALUATION_MODE, false)
                _evaluationModeFlow.value = enabled
                scope.launch { refreshRecentTraces(DEFAULT_RECENT_LIMIT) }
            }
        }
    }

    fun setEvaluationMode(context: Context, enabled: Boolean) {
        initialize(context)
        _evaluationModeFlow.value = enabled
        preferences(context.applicationContext).edit {
            putBoolean(KEY_EVALUATION_MODE, enabled)
        }
        if (enabled) {
            scope.launch { refreshRecentTraces(DEFAULT_RECENT_LIMIT) }
        } else {
            _recentTracesFlow.value = emptyList()
        }
    }

    fun insertTrace(record: DecisionTraceRecord) {
        insertTraceInternal(record, force = false)
    }

    fun logFailSafeEvent(reason: String, throwableClass: String?) {
        val record = DecisionTraceRecord(
            timestamp = System.currentTimeMillis(),
            appPackage = "com.notifsense.system",
            category = "failsafe",
            importance = 0,
            isOngoing = false,
            rawContextScores = emptyList(),
            rawContextLabel = ContextPrediction.UNKNOWN,
            smoothedContextLabel = ContextPrediction.UNKNOWN,
            smoothedConfidence = 0f,
            ruleTriggered = "failsafe",
            ruleDecision = NotificationDecision.ALLOW,
            personalizationApplied = false,
            personalizationBiasScore = 0f,
            finalDecision = NotificationDecision.ALLOW,
            explanation = "FailSafe: ${reason.take(160)}",
            schedulerIntervalMillis = 0L,
            deviceState = DeviceState(),
            ringerMode = "unknown",
            activityState = ActivityState.UNKNOWN,
            inferenceLatencyMs = 0L,
            smoothingLatencyMs = 0L,
            llmUsed = false,
            llmLatencyMs = 0L,
            llmDecision = "FAILED",
            llmReason = throwableClass?.take(80)
        )
        insertTraceInternal(record, force = true)
    }

    private fun insertTraceInternal(record: DecisionTraceRecord, force: Boolean) {
        if (!force && !_evaluationModeFlow.value) return
        val dao = traceDao ?: return
        val safeRecord = sanitizeForPrivacy(record)
        scope.launch {
            dao.insertTrace(safeRecord.toEntity())
            refreshRecentTraces(DEFAULT_RECENT_LIMIT)
        }
    }

    suspend fun getRecentTraces(limit: Int): List<DecisionTraceRecord> {
        val dao = traceDao ?: return emptyList()
        return withContext(Dispatchers.IO) {
            dao.getRecentTraces(limit).map { it.toRecord() }
        }
    }

    suspend fun getNearestTrace(
        timestamp: Long,
        appPackage: String
    ): DecisionTraceRecord? {
        val dao = traceDao ?: return null
        return withContext(Dispatchers.IO) {
            dao.getNearestTrace(timestamp, appPackage)?.toRecord()
        }
    }

    suspend fun getAggregateMetrics(): DecisionTraceAggregate {
        val dao = traceDao ?: return DecisionTraceAggregate(
            decisionCounts = emptyMap(),
            topSuppressedApps = emptyList(),
            mostCommonContexts = emptyList(),
            averageConfidence = 0f,
            averageLatencyMs = 0f
        )

        return withContext(Dispatchers.IO) {
            val counts = dao.getDecisionCounts().associate { it.name to it.count }
            val topSuppressed = dao.getTopSuppressedApps(limit = 5).map { it.name to it.count }
            val commonContexts = dao.getMostCommonContexts(limit = 5).map { it.name to it.count }
            val avgConfidence = (dao.getAverageConfidence() ?: 0.0).toFloat()
            val avgLatency = (dao.getAverageInferenceLatency() ?: 0.0).toFloat()

            DecisionTraceAggregate(
                decisionCounts = counts,
                topSuppressedApps = topSuppressed,
                mostCommonContexts = commonContexts,
                averageConfidence = avgConfidence,
                averageLatencyMs = avgLatency
            )
        }
    }

    fun clearAll() {
        val dao = traceDao ?: return
        scope.launch {
            dao.clearAll()
            _recentTracesFlow.value = emptyList()
        }
    }

    fun getCurrentRingerMode(): String {
        val ctx = appContext ?: return "unknown"
        val audioManager = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (audioManager.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_SILENT -> "silent"
            else -> "unknown"
        }
    }

    fun getDeviceInfoSummary(): String {
        return "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})"
    }

    private suspend fun refreshRecentTraces(limit: Int) {
        val dao = traceDao ?: return
        _recentTracesFlow.value = dao.getRecentTraces(limit).map { it.toRecord() }
    }

    private fun DecisionTraceRecord.toEntity(): DecisionTraceEntity {
        return DecisionTraceEntity(
            timestamp = timestamp,
            appPackage = appPackage,
            category = category,
            importance = importance,
            isOngoing = isOngoing,
            rawContextScoresJson = rawContextScores.toJsonArray(),
            rawContextLabel = rawContextLabel.name,
            smoothedContextLabel = smoothedContextLabel.name,
            smoothedConfidence = smoothedConfidence,
            ruleTriggered = ruleTriggered,
            ruleDecision = ruleDecision.name,
            personalizationApplied = personalizationApplied,
            personalizationBiasScore = personalizationBiasScore,
            finalDecision = finalDecision.name,
            explanation = explanation,
            schedulerIntervalMillis = schedulerIntervalMillis,
            deviceStateJson = mapOf(
                "screenOn" to deviceState.isScreenOn.toString(),
                "charging" to deviceState.isCharging.toString(),
                "batteryPercent" to deviceState.batteryPercent.toString(),
                "batteryLow" to deviceState.isBatteryLow.toString(),
                "ringer" to ringerMode
            ).toJsonObject(),
            activityState = activityState.name,
            inferenceLatencyMs = inferenceLatencyMs,
            smoothingLatencyMs = smoothingLatencyMs,
            llmUsed = llmUsed,
            llmLatencyMs = llmLatencyMs,
            llmDecision = llmDecision,
            llmReason = llmReason
        )
    }

    private fun sanitizeForPrivacy(record: DecisionTraceRecord): DecisionTraceRecord {
        if (!SettingsDataStore.currentSettings().privacyModeEnabled) {
            return record
        }
        return record.copy(
            rawContextScores = emptyList(),
            smoothedConfidence = 0f,
            personalizationBiasScore = 0f,
            explanation = "privacy_mode",
            schedulerIntervalMillis = 0L,
            deviceState = DeviceState(),
            ringerMode = "redacted",
            activityState = ActivityState.UNKNOWN,
            inferenceLatencyMs = 0L,
            smoothingLatencyMs = 0L,
            llmLatencyMs = 0L,
            llmReason = null
        )
    }

    private fun DecisionTraceEntity.toRecord(): DecisionTraceRecord {
        return DecisionTraceRecord(
            timestamp = timestamp,
            appPackage = appPackage,
            category = category,
            importance = importance,
            isOngoing = isOngoing,
            rawContextScores = rawContextScoresJson.parseJsonNumberArray(),
            rawContextLabel = enumOrDefault(rawContextLabel, ContextPrediction.UNKNOWN),
            smoothedContextLabel = enumOrDefault(smoothedContextLabel, ContextPrediction.UNKNOWN),
            smoothedConfidence = smoothedConfidence,
            ruleTriggered = ruleTriggered,
            ruleDecision = enumOrDefault(ruleDecision, NotificationDecision.ALLOW),
            personalizationApplied = personalizationApplied,
            personalizationBiasScore = personalizationBiasScore,
            finalDecision = enumOrDefault(finalDecision, NotificationDecision.ALLOW),
            explanation = explanation,
            schedulerIntervalMillis = schedulerIntervalMillis,
            deviceState = deviceStateJson.parseDeviceState(),
            ringerMode = deviceStateJson.parseRingerMode(),
            activityState = enumOrDefault(activityState, ActivityState.UNKNOWN),
            inferenceLatencyMs = inferenceLatencyMs,
            smoothingLatencyMs = smoothingLatencyMs,
            llmUsed = llmUsed,
            llmLatencyMs = llmLatencyMs,
            llmDecision = llmDecision,
            llmReason = llmReason
        )
    }

    private fun preferences(context: Context) = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private fun List<Float>.toJsonArray(): String {
        return joinToString(prefix = "[", postfix = "]") { value ->
            String.format(java.util.Locale.US, "%.5f", value)
        }
    }

    private fun Map<String, String>.toJsonObject(): String {
        val content = entries.joinToString(separator = ",") { entry ->
            "\"${entry.key}\":\"${entry.value.escapeJson()}\""
        }
        return "{$content}"
    }

    private fun String.escapeJson(): String {
        return replace("\\", "\\\\").replace("\"", "\\\"")
    }

    private fun String.parseJsonNumberArray(): List<Float> {
        val trimmed = trim().removePrefix("[").removeSuffix("]")
        if (trimmed.isBlank()) return emptyList()
        return trimmed.split(",").mapNotNull { token ->
            token.trim().toFloatOrNull()
        }
    }

    private fun String.parseDeviceState(): DeviceState {
        val map = parseJsonObjectToMap()
        return DeviceState(
            isScreenOn = map["screenOn"].toBooleanOrDefault(true),
            isBatteryLow = map["batteryLow"].toBooleanOrDefault(false),
            batteryPercent = map["batteryPercent"]?.toIntOrNull() ?: 100,
            isCharging = map["charging"].toBooleanOrDefault(false)
        )
    }

    private fun String.parseRingerMode(): String {
        return parseJsonObjectToMap()["ringer"] ?: "unknown"
    }

    private fun String.parseJsonObjectToMap(): Map<String, String> {
        val content = trim().removePrefix("{").removeSuffix("}")
        if (content.isBlank()) return emptyMap()
        return content.split(",").mapNotNull { pair ->
            val idx = pair.indexOf(':')
            if (idx <= 0) return@mapNotNull null
            val key = pair.substring(0, idx).trim().removeSurrounding("\"")
            val value = pair.substring(idx + 1).trim().removeSurrounding("\"")
            key to value
        }.toMap()
    }

    private fun String?.toBooleanOrDefault(default: Boolean): Boolean {
        return when (this?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> default
        }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(value: String, default: T): T {
        return enumValues<T>().firstOrNull { it.name == value } ?: default
    }
}
