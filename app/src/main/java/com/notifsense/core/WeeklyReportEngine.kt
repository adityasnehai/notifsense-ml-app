package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.SettingsDataStore
import com.notifsense.data.entity.ContextEvent
import com.notifsense.llm.LlamaRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

data class WeeklyReport(
    val totalNotifications: Int,
    val suppressRate: Float,
    val mostDistractingApp: String?,
    val peakHour: Int?,
    val focusTrend: String,
    val summaryText: String
)

object WeeklyReportEngine {
    private const val WINDOW_DAYS = 7L
    private const val WINDOW_MS = WINDOW_DAYS * 24L * 60L * 60L * 1000L
    private val activeLabels = setOf("walking", "computerwork", "moving")

    suspend fun generateWeeklyReport(context: Context): WeeklyReport {
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val dao = AppDatabase.getInstance(appContext).contextEventDao()
            val events = dao.getSince(now - WINDOW_MS)

            val totalNotifications = events.size
            val suppressCount = events.count { it.decision.equals("SUPPRESS", ignoreCase = true) }
            val suppressRate = if (totalNotifications == 0) {
                0f
            } else {
                suppressCount.toFloat() / totalNotifications.toFloat()
            }.coerceIn(0f, 1f)

            val appStats = AppStatsEngine.fromEvents(events)
            val mostDistractingApp = AppStatsEngine
                .rankMostDistracting(appStats, limit = 1)
                .firstOrNull()
                ?.appPackage

            val peakHour = events
                .groupingBy { timestampToHour(it.timestamp) }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key

            val focusTrend = computeFocusTrend(events, now)
            val summaryText = buildSummaryText(
                context = appContext,
                totalNotifications = totalNotifications,
                suppressRate = suppressRate,
                mostDistractingApp = mostDistractingApp,
                peakHour = peakHour,
                focusTrend = focusTrend
            )

            WeeklyReport(
                totalNotifications = totalNotifications,
                suppressRate = suppressRate,
                mostDistractingApp = mostDistractingApp,
                peakHour = peakHour,
                focusTrend = focusTrend,
                summaryText = summaryText
            )
        }
    }

    private suspend fun buildSummaryText(
        context: Context,
        totalNotifications: Int,
        suppressRate: Float,
        mostDistractingApp: String?,
        peakHour: Int?,
        focusTrend: String
    ): String {
        val llmSummary = maybeGenerateLlmSummary(
            context = context,
            totalNotifications = totalNotifications,
            suppressRate = suppressRate,
            mostDistractingApp = mostDistractingApp,
            peakHour = peakHour,
            focusTrend = focusTrend
        )
        if (!llmSummary.isNullOrBlank()) return llmSummary

        return "This week you received $totalNotifications notifications. " +
            "Suppression rate was ${(suppressRate * 100f).toInt()}%. " +
            "Most distracting app: ${mostDistractingApp ?: "N/A"}. " +
            "Peak hour: ${formatHour(peakHour)}. Focus trend: $focusTrend."
    }

    private suspend fun maybeGenerateLlmSummary(
        context: Context,
        totalNotifications: Int,
        suppressRate: Float,
        mostDistractingApp: String?,
        peakHour: Int?,
        focusTrend: String
    ): String? {
        val settings = SettingsDataStore.currentSettings()
        if (!settings.llmReasoningEnabled) return null
        if (!SafetyGuard.canRunLLM(context)) return null
        if (!LlamaRuntime.isReady(context)) return null
        if (!LlamaRuntime.init(context)) return null

        val prompt = buildString {
            appendLine("SYSTEM:")
            appendLine("You are a productivity assistant.")
            appendLine("Provide a concise weekly behavioral summary (max 80 words).")
            appendLine("USER:")
            appendLine("totalNotifications=$totalNotifications")
            appendLine("suppressRatePercent=${(suppressRate * 100f).toInt()}")
            appendLine("mostDistractingApp=${mostDistractingApp ?: "N/A"}")
            appendLine("peakHour=${formatHour(peakHour)}")
            appendLine("focusTrend=$focusTrend")
        }.trim()

        val raw = LlamaRuntime.generate(
            prompt = prompt,
            maxTokens = 64,
            stop = "\n"
        ) ?: return null

        val compact = raw.trim().replace(Regex("\\s+"), " ").trim()
        if (compact.isBlank()) return null
        return compact.take(300)
    }

    private fun computeFocusTrend(events: List<ContextEvent>, nowMs: Long): String {
        val todayStart = startOfDay(nowMs)
        val recentScores = mutableListOf<Int>()
        val previousScores = mutableListOf<Int>()

        for (index in 0..5) {
            val dayStart = todayStart - index * DAY_MS
            val dayEnd = if (index == 0) nowMs else dayStart + DAY_MS
            val dayEvents = events.filter { it.timestamp in dayStart until dayEnd }
            val hours = max(1f, (dayEnd - dayStart).coerceAtLeast(1L) / 3_600_000f)
            val score = computeDailyFocusScore(dayEvents, hours)
            if (index <= 2) {
                recentScores += score
            } else {
                previousScores += score
            }
        }

        val recentAvg = if (recentScores.isEmpty()) 0f else recentScores.average().toFloat()
        val previousAvg = if (previousScores.isEmpty()) recentAvg else previousScores.average().toFloat()
        val delta = recentAvg - previousAvg

        return when {
            delta > 3f -> "Improving"
            delta < -3f -> "Declining"
            else -> "Stable"
        }
    }

    private fun computeDailyFocusScore(events: List<ContextEvent>, hoursElapsed: Float): Int {
        val interruptionsPerHour = events.size.toFloat() / max(1f, hoursElapsed)
        val nightInterruptions = events.count { isNightHour(timestampToHour(it.timestamp)) }
        val activeSuppressions = events.count { event ->
            event.decision.equals("SUPPRESS", ignoreCase = true) &&
                activeLabels.any { label -> event.activityLabel.lowercase().contains(label) }
        }

        var score = 100
        score -= (interruptionsPerHour * 3f).toInt()
        score -= nightInterruptions * 2
        score += min(activeSuppressions, 10)
        return score.coerceIn(0, 100)
    }

    private fun startOfDay(timestamp: Long): Long {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timestamp
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    private fun timestampToHour(timestamp: Long): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timestamp
        return calendar.get(Calendar.HOUR_OF_DAY)
    }

    private fun isNightHour(hour: Int): Boolean {
        return hour >= 22 || hour <= 6
    }

    private fun formatHour(hour: Int?): String {
        if (hour == null || hour !in 0..23) return "N/A"
        val hour12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        val suffix = if (hour < 12) "AM" else "PM"
        return "$hour12 $suffix"
    }

    private const val DAY_MS = 24L * 60L * 60L * 1000L
}
