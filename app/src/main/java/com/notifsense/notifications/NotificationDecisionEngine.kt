package com.notifsense.notifications

import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.notifsense.core.AIMode
import com.notifsense.core.AIModeEvaluator
import com.notifsense.core.ActivityState
import com.notifsense.core.BatteryMonitor
import com.notifsense.core.ContextEngine
import com.notifsense.core.ContextPrediction
import com.notifsense.core.FailSafe
import com.notifsense.core.PersonalizationEngine
import com.notifsense.core.SafetyGuard
import com.notifsense.core.SystemPerformanceMonitor
import com.notifsense.core.AppCoroutineScopes
import com.notifsense.data.AppDatabase
import com.notifsense.data.SettingsDataStore
import com.notifsense.data.entity.ContextEvent
import com.notifsense.llm.LLMReasoningEngine
import com.notifsense.llm.LocalReasoningEngine
import com.notifsense.llm.LlamaRuntime
import com.notifsense.llm.ModelInstaller
import com.notifsense.llm.ReasoningResult
import com.notifsense.logging.DecisionTraceLogger
import com.notifsense.logging.DecisionTraceRecord
import com.notifsense.service.NotifSenseForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object NotificationDecisionEngine {
    private const val TAG = "NotificationDecisionEngine"
    private const val NEUTRAL_BIAS_MIN = -0.5f
    private const val NEUTRAL_BIAS_MAX = 0.5f
    private const val FUSION_CONFIDENCE_DELTA = 0.12f
    private const val LLM_CONFLICT_CONFIDENCE_DELTA = 0.20f
    private const val MIN_ACTIVITY_CONFIDENCE = 0.45f

    private val socialPackages = setOf(
        "com.whatsapp",
        "org.telegram.messenger",
        "com.instagram.android",
        "com.facebook.katana",
        "com.snapchat.android",
        "com.twitter.android",
        "com.linkedin.android"
    )

    private val _lastNotificationFlow = MutableStateFlow<NotificationData?>(null)
    val lastNotificationFlow: StateFlow<NotificationData?> = _lastNotificationFlow.asStateFlow()

    private val _lastRuleDecisionFlow = MutableStateFlow(NotificationDecision.ALLOW)
    val lastRuleDecisionFlow: StateFlow<NotificationDecision> = _lastRuleDecisionFlow.asStateFlow()

    private val _lastFinalDecisionFlow = MutableStateFlow(NotificationDecision.ALLOW)
    val lastFinalDecisionFlow: StateFlow<NotificationDecision> = _lastFinalDecisionFlow.asStateFlow()

    private val _lastExplanationFlow = MutableStateFlow("No reasoning yet.")
    val lastExplanationFlow: StateFlow<String> = _lastExplanationFlow.asStateFlow()

    private val _lastAdaptiveScoreFlow = MutableStateFlow(0f)
    val lastAdaptiveScoreFlow: StateFlow<Float> = _lastAdaptiveScoreFlow.asStateFlow()

    private val _lastLlmUsedFlow = MutableStateFlow(false)
    val lastLlmUsedFlow: StateFlow<Boolean> = _lastLlmUsedFlow.asStateFlow()

    private val _lastLlmLatencyMsFlow = MutableStateFlow(0L)
    val lastLlmLatencyMsFlow: StateFlow<Long> = _lastLlmLatencyMsFlow.asStateFlow()

    private val _lastLlmTokenBudgetFlow = MutableStateFlow(0)
    val lastLlmTokenBudgetFlow: StateFlow<Int> = _lastLlmTokenBudgetFlow.asStateFlow()

    private val _lastPromptPreviewFlow = MutableStateFlow("")
    val lastPromptPreviewFlow: StateFlow<String> = _lastPromptPreviewFlow.asStateFlow()

    private val _lastLlmDecisionFlow = MutableStateFlow<NotificationDecision?>(null)
    val lastLlmDecisionFlow: StateFlow<NotificationDecision?> = _lastLlmDecisionFlow.asStateFlow()

    private val _lastLlmReasonFlow = MutableStateFlow("")
    val lastLlmReasonFlow: StateFlow<String> = _lastLlmReasonFlow.asStateFlow()

    val lastDecisionFlow: StateFlow<NotificationDecision> = lastFinalDecisionFlow

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var contextEventDao: com.notifsense.data.dao.ContextEventDao? = null

    private data class ContextSignals(
        val harPrediction: ContextPrediction,
        val harConfidence: Float,
        val activityState: ActivityState,
        val activityConfidence: Float,
        val fusedPrediction: ContextPrediction,
        val fusedConfidence: Float,
        val disagreement: Boolean,
        val confidenceGap: Float
    )

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        if (appContext == null) {
            appContext = ctx
        }
        SettingsDataStore.initialize(ctx)
        SystemPerformanceMonitor.initialize(ctx)
        if (contextEventDao == null) {
            contextEventDao = AppDatabase.getInstance(ctx).contextEventDao()
        }
    }

    fun evaluate(notificationData: NotificationData): NotificationDecision {
        val decisionStart = SystemClock.elapsedRealtime()
        val contextSignals = buildContextSignals()
        val contextPrediction = contextSignals.fusedPrediction
        val contextLabel = contextPrediction.name
        val settings = SettingsDataStore.currentSettings()
        val context = appContext
        val safetyStatus = context?.let { SafetyGuard.refresh(it) }
        val aiMode = settings.aiMode
        val effectiveMode = if (safetyStatus?.degradeToRuleOnly == true) {
            AIMode.RULE_ONLY
        } else {
            aiMode
        }
        AIModeEvaluator.setMode(effectiveMode)

        val ruleDecision = decide(contextPrediction, notificationData)
        val adaptiveScore = PersonalizationEngine.getAdaptiveScore(
            contextLabel = contextLabel,
            appPackage = notificationData.packageName
        )
        val adaptiveDecision = if (effectiveMode.allowsPersonalization()) {
            applyAdaptiveBias(
                contextPrediction = contextPrediction,
                notificationData = notificationData,
                currentDecision = ruleDecision,
                adaptiveScore = adaptiveScore
            )
        } else {
            ruleDecision
        }
        val personalizationApplied = adaptiveDecision != ruleDecision
        val baseDecision = if (effectiveMode.allowsPersonalization()) adaptiveDecision else ruleDecision

        val reasoningResult = if (effectiveMode.allowsLlm()) {
            resolveReasoning(
                contextSignals = contextSignals,
                notificationData = notificationData,
                ruleDecision = baseDecision,
                personalizationBias = adaptiveScore
            )
        } else {
            LocalReasoningEngine.reason(
                contextPrediction = contextPrediction,
                notificationData = notificationData,
                ruleDecision = baseDecision
            )
        }

        val decisionLatencyMs = (SystemClock.elapsedRealtime() - decisionStart).coerceAtLeast(0L)
        SystemPerformanceMonitor.recordLlmLatency(reasoningResult.llmLatencyMs)
        SystemPerformanceMonitor.recordNotificationDecisionLatency(decisionLatencyMs)
        appContext?.let { context ->
            BatteryMonitor.sample(
                context = context,
                llmUsed = reasoningResult.llmUsed,
                mode = effectiveMode
            )
            SystemPerformanceMonitor.sampleSystem(context)
        }
        AIModeEvaluator.recordDecision(
            mode = effectiveMode,
            ruleDecision = ruleDecision,
            finalDecision = reasoningResult.finalDecision,
            llmDecision = reasoningResult.llmDecision,
            llmUsed = reasoningResult.llmUsed,
            personalizationApplied = personalizationApplied,
            latencyMs = decisionLatencyMs,
            contextConfidence = contextSignals.fusedConfidence
        )

        _lastNotificationFlow.value = notificationData
        _lastRuleDecisionFlow.value = ruleDecision
        _lastFinalDecisionFlow.value = reasoningResult.finalDecision
        _lastExplanationFlow.value = reasoningResult.explanation
        _lastAdaptiveScoreFlow.value = adaptiveScore
        _lastLlmUsedFlow.value = reasoningResult.llmUsed
        _lastLlmLatencyMsFlow.value = reasoningResult.llmLatencyMs
        _lastLlmTokenBudgetFlow.value = reasoningResult.tokenBudgetUsed
        _lastPromptPreviewFlow.value = reasoningResult.promptPreview
        _lastLlmDecisionFlow.value = reasoningResult.llmDecision
        _lastLlmReasonFlow.value = reasoningResult.llmReason.orEmpty()
        val ruleTriggered = buildRuleTriggered(contextPrediction, notificationData, ruleDecision)
        val confidenceBreakdown = buildConfidenceBreakdown(ContextEngine.latestRawScoresFlow.value)
        val llmReasonShort = reasoningResult.llmReason?.take(120)
        val eventRuleTriggered = if (reasoningResult.llmUsed) null else ruleTriggered

        logDecisionTrace(
            notificationData = notificationData,
            ruleDecision = ruleDecision,
            ruleTriggered = ruleTriggered,
            personalizationApplied = personalizationApplied,
            adaptiveScore = adaptiveScore,
            reasoningResult = reasoningResult
        )

        logContextEvent(
            notificationData = notificationData,
            contextLabel = contextPrediction.name,
            contextConfidence = contextSignals.fusedConfidence,
            finalDecision = reasoningResult.finalDecision,
            llmUsed = reasoningResult.llmUsed,
            personalizationApplied = personalizationApplied,
            safetyGuardState = safetyStatus?.reasons?.joinToString(separator = " ")?.ifBlank { "healthy" }
                ?: "healthy",
            ruleTriggered = eventRuleTriggered,
            confidenceBreakdown = confidenceBreakdown,
            llmReasonShort = llmReasonShort
        )

        Log.d(
            TAG,
            "mode=${effectiveMode.storageValue} rule=$ruleDecision adaptive=$adaptiveDecision score=$adaptiveScore " +
                "final=${reasoningResult.finalDecision} llmUsed=${reasoningResult.llmUsed} " +
                "fusedContext=$contextPrediction har=${contextSignals.harPrediction} " +
                "harConf=${contextSignals.harConfidence} activity=${contextSignals.activityState} " +
                "activityConf=${contextSignals.activityConfidence} app=${notificationData.packageName}"
        )
        return reasoningResult.finalDecision
    }

    fun decide(
        contextPrediction: ContextPrediction,
        notificationData: NotificationData
    ): NotificationDecision {
        return when (contextPrediction) {
            ContextPrediction.SLEEPING -> {
                if (notificationData.importance <= NotificationManager.IMPORTANCE_LOW) {
                    NotificationDecision.SUPPRESS
                } else {
                    NotificationDecision.ALLOW
                }
            }

            ContextPrediction.IN_MEETING -> {
                if (isSocialApp(notificationData.packageName)) {
                    NotificationDecision.SUPPRESS
                } else {
                    NotificationDecision.ALLOW
                }
            }

            ContextPrediction.WALKING -> {
                if (notificationData.importance >= NotificationManager.IMPORTANCE_HIGH) {
                    NotificationDecision.ALLOW
                } else {
                    NotificationDecision.DELAY
                }
            }

            ContextPrediction.STATIONARY -> NotificationDecision.ALLOW
            else -> NotificationDecision.ALLOW
        }
    }

    fun onNotificationRemoved(notificationData: NotificationData) {
        Log.d(TAG, "Notification removed from ${notificationData.packageName}")
    }

    private fun resolveReasoning(
        contextSignals: ContextSignals,
        notificationData: NotificationData,
        ruleDecision: NotificationDecision,
        personalizationBias: Float
    ): ReasoningResult {
        val fallbackResult = LocalReasoningEngine.reason(
            contextPrediction = contextSignals.fusedPrediction,
            notificationData = notificationData,
            ruleDecision = ruleDecision
        )

        val context = appContext ?: return fallbackResult
        val settings = SettingsDataStore.currentSettings()
        if (!settings.llmReasoningEnabled) {
            return fallbackResult
        }
        if (settings.llmPermanentlyDisabled) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM disabled by fail-safe. Re-enable manually in settings."
            )
        }
        val cooldownUntil = settings.llmCooldownUntilMs
        if (cooldownUntil != null && cooldownUntil > System.currentTimeMillis()) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM cooldown active until $cooldownUntil."
            )
        }

        if (Looper.getMainLooper().isCurrentThread) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM skipped: called from main thread."
            )
        }
        if (!LlamaRuntime.isBackendSupported()) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM skipped: backend not available in this build."
            )
        }

        if (!ModelInstaller.isInstalled(context)) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM skipped: model not installed."
            )
        }

        val safetyStatus = SafetyGuard.refresh(context)
        if (!safetyStatus.canRunLlm) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\n${SafetyGuard.disableReasonSummary(context)}"
            )
        }

        val deviceState = NotifSenseForegroundService.latestDeviceStateFlow.value
        if (!(deviceState.isScreenOn || notificationData.importance >= NotificationManager.IMPORTANCE_HIGH)) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM skipped: screen off and non-high notification."
            )
        }

        val fusedConfidence = contextSignals.fusedConfidence
        val threshold = settings.llmConfidenceThreshold
        val neutralBias = personalizationBias in NEUTRAL_BIAS_MIN..NEUTRAL_BIAS_MAX
        val categoryEligible = isAmbiguousCategory(notificationData)
        val ambiguousDecision = fusedConfidence < threshold && neutralBias && categoryEligible
        val conflictTieBreak = contextSignals.disagreement &&
            contextSignals.confidenceGap <= LLM_CONFLICT_CONFIDENCE_DELTA &&
            contextSignals.activityConfidence >= MIN_ACTIVITY_CONFIDENCE &&
            categoryEligible
        if (!ambiguousDecision && !conflictTieBreak) {
            return fallbackResult.copy(
                explanation = "${fallbackResult.explanation}\n\nLLM skipped: decision confidence already high."
            )
        }

        return runBlocking {
            FailSafe.runLlmGuarded(
                context = context,
                timeoutMs = 1_600L,
                operationName = "notification_reasoning:${notificationData.packageName}"
            ) {
                LLMReasoningEngine.reason(
                    appContext = context,
                    contextPrediction = contextSignals.fusedPrediction,
                    harPrediction = contextSignals.harPrediction,
                    harConfidence = contextSignals.harConfidence,
                    activityState = contextSignals.activityState,
                    activityConfidence = contextSignals.activityConfidence,
                    contextConflict = contextSignals.disagreement,
                    notificationData = notificationData,
                    ruleDecision = ruleDecision,
                    personalizationBiasScore = personalizationBias,
                    deviceState = deviceState
                )
            }.getOrElse { throwable ->
                Log.w(TAG, "LLM reasoning failed, using fallback", throwable)
                fallbackResult.copy(
                    explanation = "${fallbackResult.explanation}\n\nLLM fallback: ${throwable.javaClass.simpleName}."
                )
            }
        }
    }

    private fun applyAdaptiveBias(
        contextPrediction: ContextPrediction,
        notificationData: NotificationData,
        currentDecision: NotificationDecision,
        adaptiveScore: Float
    ): NotificationDecision {
        val contextLabel = contextPrediction.name
        val repeatedPositiveOverride = PersonalizationEngine.hasRepeatedPositiveOverride(
            contextLabel = contextLabel,
            appPackage = notificationData.packageName
        )

        if (repeatedPositiveOverride &&
            (currentDecision == NotificationDecision.SUPPRESS ||
                currentDecision == NotificationDecision.DELAY)
        ) {
            return NotificationDecision.ALLOW
        }

        return when {
            adaptiveScore > 0.5f -> NotificationDecision.ALLOW
            adaptiveScore < -0.5f && notificationData.isOngoing.not() -> NotificationDecision.SUPPRESS
            else -> currentDecision
        }
    }

    private fun isSocialApp(packageName: String): Boolean {
        return socialPackages.any { packageName == it || packageName.startsWith("$it.") }
    }

    private fun isAmbiguousCategory(notificationData: NotificationData): Boolean {
        val category = notificationData.category.lowercase()
        return category.contains("social") ||
            category.contains("promo") ||
            category.contains("msg") ||
            isSocialApp(notificationData.packageName)
    }

    private fun logDecisionTrace(
        notificationData: NotificationData,
        ruleDecision: NotificationDecision,
        ruleTriggered: String,
        personalizationApplied: Boolean,
        adaptiveScore: Float,
        reasoningResult: ReasoningResult
    ) {
        val schedulerDecision = NotifSenseForegroundService.schedulerDecisionFlow.value
        val deviceState = NotifSenseForegroundService.latestDeviceStateFlow.value
        val activityState = NotifSenseForegroundService.latestActivityStateFlow.value
        val metrics = com.notifsense.core.PerformanceMonitor.metricsFlow.value

        DecisionTraceLogger.insertTrace(
            DecisionTraceRecord(
                timestamp = System.currentTimeMillis(),
                appPackage = notificationData.packageName,
                category = notificationData.category,
                importance = notificationData.importance,
                isOngoing = notificationData.isOngoing,
                rawContextScores = ContextEngine.latestRawScoresFlow.value,
                rawContextLabel = ContextEngine.latestRawContextFlow.value,
                smoothedContextLabel = ContextEngine.latestSmoothedContextFlow.value,
                smoothedConfidence = ContextEngine.latestSmoothedConfidenceFlow.value,
                ruleTriggered = ruleTriggered,
                ruleDecision = ruleDecision,
                personalizationApplied = personalizationApplied,
                personalizationBiasScore = adaptiveScore,
                finalDecision = reasoningResult.finalDecision,
                explanation = reasoningResult.explanation,
                schedulerIntervalMillis = schedulerDecision.delayMillis,
                deviceState = deviceState,
                ringerMode = DecisionTraceLogger.getCurrentRingerMode(),
                activityState = activityState,
                inferenceLatencyMs = metrics.inferenceLatencyMs,
                smoothingLatencyMs = metrics.smoothingLatencyMs,
                llmUsed = reasoningResult.llmUsed,
                llmLatencyMs = reasoningResult.llmLatencyMs,
                llmDecision = reasoningResult.llmDecision?.name,
                llmReason = reasoningResult.llmReason
            )
        )
    }

    private fun logContextEvent(
        notificationData: NotificationData,
        contextLabel: String,
        contextConfidence: Float,
        finalDecision: NotificationDecision,
        llmUsed: Boolean,
        personalizationApplied: Boolean,
        safetyGuardState: String,
        ruleTriggered: String?,
        confidenceBreakdown: String?,
        llmReasonShort: String?
    ) {
        val dao = contextEventDao ?: return
        val event = ContextEvent(
            timestamp = System.currentTimeMillis(),
            appPackage = notificationData.packageName,
            activityLabel = contextLabel,
            confidence = contextConfidence.coerceIn(0f, 1f),
            decision = finalDecision.name,
            llmUsed = llmUsed,
            personalizationApplied = personalizationApplied,
            safetyGuardState = safetyGuardState.take(120),
            ruleTriggered = ruleTriggered,
            confidenceBreakdown = confidenceBreakdown,
            llmReasonShort = llmReasonShort?.take(120)
        )
        AppCoroutineScopes.applicationScope.launch(Dispatchers.IO) {
            runCatching { dao.insert(event) }
        }
    }

    private fun buildContextSignals(): ContextSignals {
        val harPrediction = ContextEngine.getLatestContext()
        val harConfidence = ContextEngine.latestSmoothedConfidenceFlow.value.coerceIn(0f, 1f)
        val activityState = NotifSenseForegroundService.latestActivityStateFlow.value
        val activityConfidence = NotifSenseForegroundService.latestActivityConfidenceFlow.value
            .coerceIn(0f, 1f)
        val activityMappedPrediction = activityToContextPrediction(activityState)
        val disagreement = activityMappedPrediction != ContextPrediction.UNKNOWN &&
            activityMappedPrediction != harPrediction
        val confidenceGap = abs(harConfidence - activityConfidence)
        val fusedPrediction = fusePrediction(
            harPrediction = harPrediction,
            harConfidence = harConfidence,
            activityMappedPrediction = activityMappedPrediction,
            activityConfidence = activityConfidence
        )
        val fusedConfidence = max(harConfidence, activityConfidence).coerceIn(0f, 1f)
        return ContextSignals(
            harPrediction = harPrediction,
            harConfidence = harConfidence,
            activityState = activityState,
            activityConfidence = activityConfidence,
            fusedPrediction = fusedPrediction,
            fusedConfidence = fusedConfidence,
            disagreement = disagreement,
            confidenceGap = confidenceGap
        )
    }

    private fun fusePrediction(
        harPrediction: ContextPrediction,
        harConfidence: Float,
        activityMappedPrediction: ContextPrediction,
        activityConfidence: Float
    ): ContextPrediction {
        if (activityMappedPrediction == ContextPrediction.UNKNOWN ||
            activityConfidence < MIN_ACTIVITY_CONFIDENCE
        ) {
            return harPrediction
        }
        if (activityMappedPrediction == harPrediction) {
            return harPrediction
        }
        val confidenceGap = abs(harConfidence - activityConfidence)
        return if (activityConfidence > harConfidence && confidenceGap >= FUSION_CONFIDENCE_DELTA) {
            activityMappedPrediction
        } else {
            harPrediction
        }
    }

    private fun activityToContextPrediction(activityState: ActivityState): ContextPrediction {
        return when (activityState) {
            ActivityState.STILL -> ContextPrediction.STATIONARY
            ActivityState.WALKING -> ContextPrediction.WALKING
            ActivityState.RUNNING -> ContextPrediction.RUNNING
            ActivityState.IN_VEHICLE -> ContextPrediction.DRIVING
            ActivityState.UNKNOWN -> ContextPrediction.UNKNOWN
        }
    }

    private fun buildConfidenceBreakdown(rawScores: List<Float>): String? {
        if (rawScores.isEmpty()) return null
        val breakdown = rawScores
            .mapIndexed { index, score ->
                ContextPrediction.fromIndex(index) to score.coerceIn(0f, 1f)
            }
            .sortedByDescending { it.second }
            .take(3)
            .joinToString(separator = ", ") { (label, score) ->
                "${formatContextLabel(label)} ${(score * 100f).roundToInt()}%"
            }
        return if (breakdown.isBlank()) null else breakdown
    }

    private fun formatContextLabel(prediction: ContextPrediction): String {
        return prediction.name.lowercase()
            .split("_")
            .joinToString(separator = "") { part ->
                part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
    }

    private fun buildRuleTriggered(
        contextPrediction: ContextPrediction,
        notificationData: NotificationData,
        decision: NotificationDecision
    ): String {
        return when (contextPrediction) {
            ContextPrediction.SLEEPING -> {
                if (notificationData.importance <= NotificationManager.IMPORTANCE_LOW) {
                    "SLEEPING_LOW_IMPORTANCE"
                } else {
                    "SLEEPING_HIGH_IMPORTANCE"
                }
            }
            ContextPrediction.IN_MEETING -> {
                if (isSocialApp(notificationData.packageName)) "IN_MEETING_SOCIAL_APP" else "IN_MEETING_DEFAULT"
            }
            ContextPrediction.WALKING -> {
                if (notificationData.importance >= NotificationManager.IMPORTANCE_HIGH) {
                    "WALKING_HIGH_IMPORTANCE"
                } else {
                    "LOW_IMPORTANCE_WHILE_WALKING"
                }
            }
            ContextPrediction.STATIONARY -> "STATIONARY_ALLOW"
            else -> "FALLBACK_${decision.name}"
        }
    }
}
