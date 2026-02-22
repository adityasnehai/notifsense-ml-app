package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Calendar

data class DailySummary(
    val total: Int,
    val allowCount: Int,
    val delayCount: Int,
    val suppressCount: Int,
    val suppressRate: Float,
    val mostFrequentApp: String?,
    val busiestHour: Int?,
    val summaryText: String
)

object DailySummaryEngine {
    fun summaryFlow(context: Context): Flow<DailySummary> {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        return dao.getLast24Hours().map { events ->
            buildSummary(events)
        }
    }

    private fun buildSummary(events: List<ContextEvent>): DailySummary {
        if (events.isEmpty()) {
            return DailySummary(
                total = 0,
                allowCount = 0,
                delayCount = 0,
                suppressCount = 0,
                suppressRate = 0f,
                mostFrequentApp = null,
                busiestHour = null,
                summaryText = "No notification decisions in the last 24h."
            )
        }

        val total = events.size
        val allowCount = events.count { it.decision.equals("ALLOW", ignoreCase = true) }
        val delayCount = events.count { it.decision.equals("DELAY", ignoreCase = true) }
        val suppressCount = events.count { it.decision.equals("SUPPRESS", ignoreCase = true) }
        val suppressRate = suppressCount.toFloat() / total.toFloat()

        val mostFrequentApp = events
            .groupingBy { it.appPackage }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

        val busiestHour = events
            .groupingBy { timestampToHour(it.timestamp) }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

        val suppressPercentText = "${(suppressRate * 100f).toInt()}%"
        return DailySummary(
            total = total,
            allowCount = allowCount,
            delayCount = delayCount,
            suppressCount = suppressCount,
            suppressRate = suppressRate.coerceIn(0f, 1f),
            mostFrequentApp = mostFrequentApp,
            busiestHour = busiestHour,
            summaryText = "In the last 24 hours you received $total notifications. " +
                "$suppressPercentText were suppressed. " +
                "Most active app: ${mostFrequentApp ?: "N/A"}. " +
                "Peak hour: ${formatHour(busiestHour)}."
        )
    }

    private fun timestampToHour(timestamp: Long): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = timestamp
        return calendar.get(Calendar.HOUR_OF_DAY)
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
}
