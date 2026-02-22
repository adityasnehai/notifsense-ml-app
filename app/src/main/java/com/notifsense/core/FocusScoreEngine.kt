package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

data class FocusScoreResult(
    val score: Int,
    val interruptionsPerHour: Float,
    val nightInterruptions: Int,
    val activeContextSuppressions: Int,
    val explanation: String
)

object FocusScoreEngine {
    private val activeLabels = setOf("walking", "computerwork", "moving")

    fun todayScoreFlow(context: Context): Flow<FocusScoreResult> {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        return dao.getAll().map { events ->
            val dayStart = startOfToday()
            val todayEvents = events.filter { it.timestamp >= dayStart }
            compute(todayEvents, dayStart)
        }
    }

    private fun compute(events: List<ContextEvent>, dayStartMs: Long): FocusScoreResult {
        val now = System.currentTimeMillis()
        val elapsedHours = max(1f, (now - dayStartMs).coerceAtLeast(1L) / 3_600_000f)
        val interruptionsPerHour = events.size.toFloat() / elapsedHours

        val nightInterruptions = events.count { isNightHour(timestampToHour(it.timestamp)) }
        val activeSuppressions = events.count { event ->
            event.decision.equals("SUPPRESS", ignoreCase = true) &&
                activeLabels.any { label ->
                    event.activityLabel.lowercase().contains(label)
                }
        }

        var score = 100
        score -= (interruptionsPerHour * 3f).toInt()
        score -= nightInterruptions * 2
        score += min(activeSuppressions, 10)
        score = score.coerceIn(0, 100)

        if (events.isEmpty()) {
            return FocusScoreResult(
                score = score,
                interruptionsPerHour = interruptionsPerHour,
                nightInterruptions = nightInterruptions,
                activeContextSuppressions = activeSuppressions,
                explanation = "No interruptions recorded today."
            )
        }

        return FocusScoreResult(
            score = score,
            interruptionsPerHour = interruptionsPerHour,
            nightInterruptions = nightInterruptions,
            activeContextSuppressions = activeSuppressions,
            explanation = "Focus score decreased due to frequent interruptions and night notifications. " +
                "Suppressing notifications while active improved your score."
        )
    }

    private fun startOfToday(): Long {
        val calendar = Calendar.getInstance()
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
}
