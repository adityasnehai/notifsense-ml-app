package com.notifsense.core

import android.content.Context
import android.os.Looper
import com.notifsense.data.AppDatabase
import com.notifsense.data.FeedbackDao
import com.notifsense.data.FeedbackEntity
import com.notifsense.notifications.NotificationDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.exp

enum class FeedbackUserAction {
    DISMISSED,
    ENGAGED,
    APP_OPENED_AFTER_SUPPRESS,
    QUICK_INTERACTION_AFTER_DELAY
}

data class AdaptiveStats(
    val totalFeedbackCount: Int = 0,
    val topAdaptedApps: List<String> = emptyList()
)

object PersonalizationEngine {
    private const val MAX_HISTORY = 60
    private const val TOP_APPS_LIMIT = 3
    private const val DECAY_HOURS = 72.0

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scoreCache = mutableMapOf<String, Float>()

    @Volatile
    private var feedbackDao: FeedbackDao? = null

    private val _adaptiveStatsFlow = MutableStateFlow(AdaptiveStats())
    val adaptiveStatsFlow: StateFlow<AdaptiveStats> = _adaptiveStatsFlow.asStateFlow()

    fun initialize(context: Context) {
        if (feedbackDao != null) return
        synchronized(this) {
            if (feedbackDao == null) {
                feedbackDao = AppDatabase.getInstance(context).feedbackDao()
                scope.launch { refreshAdaptiveStats() }
            }
        }
    }

    fun getAdaptiveScore(contextLabel: String, appPackage: String): Float {
        val dao = feedbackDao ?: return 0f
        val key = cacheKey(contextLabel, appPackage)
        synchronized(scoreCache) {
            scoreCache[key]?.let { return it }
        }
        if (Looper.getMainLooper().isCurrentThread) {
            // Avoid accidental main-thread blocking; warm cache asynchronously.
            scope.launch {
                val score = computeAdaptiveScore(dao, contextLabel, appPackage)
                synchronized(scoreCache) {
                    scoreCache[key] = score
                }
            }
            return 0f
        }

        val score = runBlocking(Dispatchers.IO) {
            computeAdaptiveScore(dao, contextLabel, appPackage)
        }

        synchronized(scoreCache) {
            scoreCache[key] = score
        }
        return score
    }

    fun hasRepeatedPositiveOverride(contextLabel: String, appPackage: String): Boolean {
        val dao = feedbackDao ?: return false
        if (Looper.getMainLooper().isCurrentThread) {
            return false
        }
        return runBlocking(Dispatchers.IO) {
            val entries = dao.getFeedbackForPair(
                contextLabel = contextLabel,
                appPackage = appPackage,
                limit = 30
            )

            val relevant = entries.filter {
                it.decision == NotificationDecision.SUPPRESS.name ||
                    it.decision == NotificationDecision.DELAY.name
            }
            if (relevant.size < 3) return@runBlocking false

            val positive = relevant.count {
                it.userAction == FeedbackUserAction.ENGAGED.name ||
                    it.userAction == FeedbackUserAction.APP_OPENED_AFTER_SUPPRESS.name ||
                    it.userAction == FeedbackUserAction.QUICK_INTERACTION_AFTER_DELAY.name
            }

            positive.toFloat() / relevant.size.toFloat() >= 0.7f
        }
    }

    fun recordFeedback(
        contextLabel: String,
        appPackage: String,
        category: String,
        decision: NotificationDecision,
        userAction: FeedbackUserAction,
        timestamp: Long = System.currentTimeMillis()
    ) {
        val dao = feedbackDao ?: return
        val entity = FeedbackEntity(
            contextLabel = contextLabel,
            appPackage = appPackage,
            category = category,
            decision = decision.name,
            userAction = userAction.name,
            timestamp = timestamp
        )

        scope.launch {
            dao.insertFeedback(entity)
            updateScoreForPair(dao, contextLabel, appPackage)
            refreshAdaptiveStats()
        }
    }

    fun resetPersonalization() {
        val dao = feedbackDao ?: return
        scope.launch {
            dao.clearAll()
            synchronized(scoreCache) { scoreCache.clear() }
            _adaptiveStatsFlow.value = AdaptiveStats()
        }
    }

    private suspend fun refreshAdaptiveStats() {
        val dao = feedbackDao ?: return
        val count = dao.getTotalFeedbackCount()
        val topApps = dao.getTopAppPackages(TOP_APPS_LIMIT)
        _adaptiveStatsFlow.value = AdaptiveStats(
            totalFeedbackCount = count,
            topAdaptedApps = topApps
        )
    }

    private suspend fun updateScoreForPair(
        dao: FeedbackDao,
        contextLabel: String,
        appPackage: String
    ) {
        val key = cacheKey(contextLabel, appPackage)
        val score = computeAdaptiveScore(dao, contextLabel, appPackage)
        synchronized(scoreCache) { scoreCache[key] = score }
    }

    private suspend fun computeAdaptiveScore(
        dao: FeedbackDao,
        contextLabel: String,
        appPackage: String
    ): Float {
        val entries = dao.getFeedbackForPair(
            contextLabel = contextLabel,
            appPackage = appPackage,
            limit = MAX_HISTORY
        )
        if (entries.isEmpty()) return 0f

        val now = System.currentTimeMillis()
        var positiveWeight = 0.0
        var negativeWeight = 0.0

        entries.forEach { item ->
            val ageHours = ((now - item.timestamp).coerceAtLeast(0L)).toDouble() / 3_600_000.0
            val decay = exp(-ageHours / DECAY_HOURS)
            val signal = signalFor(item)
            when {
                signal > 0.0 -> positiveWeight += signal * decay
                signal < 0.0 -> negativeWeight += -signal * decay
            }
        }

        if (positiveWeight + negativeWeight == 0.0) return 0f
        val score = (positiveWeight - negativeWeight) / (positiveWeight + negativeWeight)
        return score.toFloat().coerceIn(-1f, 1f)
    }

    private fun signalFor(item: FeedbackEntity): Double {
        val actionSignal = when (item.userAction) {
            FeedbackUserAction.ENGAGED.name -> 1.0
            FeedbackUserAction.APP_OPENED_AFTER_SUPPRESS.name -> 1.2
            FeedbackUserAction.QUICK_INTERACTION_AFTER_DELAY.name -> 0.8
            FeedbackUserAction.DISMISSED.name -> -1.0
            else -> 0.0
        }

        return when {
            actionSignal > 0.0 && item.decision == NotificationDecision.SUPPRESS.name ->
                actionSignal + 0.4
            actionSignal > 0.0 && item.decision == NotificationDecision.DELAY.name ->
                actionSignal + 0.2
            actionSignal < 0.0 && item.decision == NotificationDecision.ALLOW.name ->
                actionSignal - 0.2
            else -> actionSignal
        }
    }

    private fun cacheKey(contextLabel: String, appPackage: String): String {
        return "$contextLabel|$appPackage"
    }
}
