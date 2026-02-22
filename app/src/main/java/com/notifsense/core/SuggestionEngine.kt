package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.SettingsDataStore
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class Suggestion(
    val id: String,
    val title: String,
    val description: String,
    val actionType: String
)

object SuggestionEngine {
    private const val MAX_SUGGESTIONS = 3
    private const val WINDOW_MS = 7L * 24L * 60L * 60L * 1000L
    private val activeLabels = setOf("walking", "computerwork", "moving")

    suspend fun generateSuggestions(
        context: Context,
        weeklyReport: WeeklyReport
    ): List<Suggestion> {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            val dao = AppDatabase.getInstance(appContext).contextEventDao()
            val now = System.currentTimeMillis()
            val events = dao.getSince(now - WINDOW_MS)
            val dismissedIds = SettingsDataStore.currentSettings().dismissedSuggestionIds

            val suggestions = mutableListOf<Suggestion>()
            appendHighDistractionSuggestion(weeklyReport, events, suggestions)
            appendNightSuggestion(events, suggestions)
            appendActiveStateSuggestion(events, suggestions)

            suggestions
                .distinctBy { it.id }
                .filterNot { dismissedIds.contains(it.id) }
                .take(MAX_SUGGESTIONS)
        }
    }

    suspend fun acceptSuggestion(suggestion: Suggestion) {
        SettingsDataStore.acceptSuggestionAction(suggestion.actionType)
    }

    suspend fun dismissSuggestion(suggestion: Suggestion) {
        SettingsDataStore.dismissSuggestionFor7Days(suggestion.id)
    }

    private fun appendHighDistractionSuggestion(
        weeklyReport: WeeklyReport,
        events: List<ContextEvent>,
        suggestions: MutableList<Suggestion>
    ) {
        val topApp = weeklyReport.mostDistractingApp ?: return
        val topStats = AppStatsEngine.fromEvents(events).firstOrNull { it.appPackage == topApp } ?: return
        if (AppStatsEngine.distractionLevel(topStats) == DistractionLevel.LOW) return

        val normalizedAppKey = normalizeActionKey(topApp)
        suggestions += Suggestion(
            id = "high_distraction_$normalizedAppKey",
            title = "Reduce interruptions from $topApp",
            description = "$topApp causes frequent interruptions this week.",
            actionType = "ENABLE_STRICT_SUPPRESS_$normalizedAppKey"
        )
    }

    private fun appendNightSuggestion(
        events: List<ContextEvent>,
        suggestions: MutableList<Suggestion>
    ) {
        val nightInterruptions = events.count { event ->
            val hour = timestampToHour(event.timestamp)
            hour >= 22 || hour <= 6
        }
        if (nightInterruptions < 10) return

        suggestions += Suggestion(
            id = "night_filtering",
            title = "Enable stronger night filtering",
            description = "You had $nightInterruptions interruptions at night this week.",
            actionType = "REDUCE_SOCIAL_AT_NIGHT"
        )
    }

    private fun appendActiveStateSuggestion(
        events: List<ContextEvent>,
        suggestions: MutableList<Suggestion>
    ) {
        val activeEvents = events.filter { event ->
            activeLabels.any { label -> event.activityLabel.lowercase(Locale.US).contains(label) }
        }
        if (activeEvents.size < 12) return

        val activeSuppressRate = activeEvents.count {
            it.decision.equals("SUPPRESS", ignoreCase = true)
        }.toFloat() / activeEvents.size.toFloat()

        if (activeSuppressRate >= 0.3f) return

        suggestions += Suggestion(
            id = "active_state_suppress",
            title = "Strengthen filtering while active",
            description = "Consider suppressing low-importance social notifications while walking.",
            actionType = "ENABLE_STRICT_SUPPRESS_WHILE_ACTIVE"
        )
    }

    private fun normalizeActionKey(text: String): String {
        return text.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "_")
    }

    private fun timestampToHour(timestamp: Long): Int {
        val calendar = java.util.Calendar.getInstance()
        calendar.timeInMillis = timestamp
        return calendar.get(java.util.Calendar.HOUR_OF_DAY)
    }
}
