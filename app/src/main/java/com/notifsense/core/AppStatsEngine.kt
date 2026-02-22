package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class AppStats(
    val appPackage: String,
    val total: Int,
    val allowCount: Int,
    val delayCount: Int,
    val suppressCount: Int,
    val suppressRate: Float,
    val avgConfidence: Float
)

enum class DistractionLevel {
    LOW,
    MODERATE,
    HIGH
}

object AppStatsEngine {
    fun appStatsFlow(context: Context): Flow<List<AppStats>> {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        return dao.getLast24Hours().map(::fromEvents)
    }

    suspend fun getMostDistractingApps(
        context: Context,
        limit: Int = 5
    ): List<AppStats> {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        val since = System.currentTimeMillis() - LAST_24H_MILLIS
        val stats = fromEvents(dao.getSince(since))
        return rankMostDistracting(stats, limit)
    }

    fun rankMostDistracting(
        stats: List<AppStats>,
        limit: Int = 5
    ): List<AppStats> {
        return stats
            .sortedByDescending { distractionScore(it) }
            .take(limit.coerceAtLeast(1))
    }

    suspend fun getAppStats(
        context: Context,
        appPackage: String
    ): AppStats? {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        val since = System.currentTimeMillis() - LAST_24H_MILLIS
        val stats = fromEvents(dao.getSince(since))
        return stats.firstOrNull { it.appPackage == appPackage }
    }

    fun distractionLevel(stats: AppStats): DistractionLevel {
        return when {
            stats.total > 25 && stats.suppressRate < 0.3f -> DistractionLevel.HIGH
            stats.total > 15 -> DistractionLevel.MODERATE
            else -> DistractionLevel.LOW
        }
    }

    fun fromEvents(events: List<ContextEvent>): List<AppStats> {
        return events
            .groupBy { it.appPackage }
            .map { (appPackage, appEvents) ->
                val total = appEvents.size
                val allowCount = appEvents.count { it.decision.equals("ALLOW", ignoreCase = true) }
                val delayCount = appEvents.count { it.decision.equals("DELAY", ignoreCase = true) }
                val suppressCount = appEvents.count { it.decision.equals("SUPPRESS", ignoreCase = true) }
                val suppressRate = if (total == 0) 0f else suppressCount.toFloat() / total.toFloat()
                val avgConfidence = if (total == 0) 0f else {
                    appEvents.map { it.confidence }.average().toFloat().coerceIn(0f, 1f)
                }

                AppStats(
                    appPackage = appPackage,
                    total = total,
                    allowCount = allowCount,
                    delayCount = delayCount,
                    suppressCount = suppressCount,
                    suppressRate = suppressRate.coerceIn(0f, 1f),
                    avgConfidence = avgConfidence
                )
            }
            .sortedWith(compareByDescending<AppStats> { it.total }.thenBy { it.appPackage })
    }

    private fun distractionScore(stats: AppStats): Float {
        val interruptionsPerHour = stats.total / 24f
        return stats.total.toFloat() * (1f - stats.suppressRate) * interruptionsPerHour
    }

    private const val LAST_24H_MILLIS = 24 * 60 * 60 * 1000L
}
