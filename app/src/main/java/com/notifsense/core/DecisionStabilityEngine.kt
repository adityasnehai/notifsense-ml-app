package com.notifsense.core

import android.content.Context
import com.notifsense.data.AppDatabase
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class DecisionStabilityStats(
    val total: Int,
    val ruleBasedRate: Float,
    val personalizationRate: Float,
    val llmAssistedRate: Float,
    val summaryText: String
)

object DecisionStabilityEngine {
    fun statsFlow(context: Context): Flow<DecisionStabilityStats> {
        val dao = AppDatabase.getInstance(context.applicationContext).contextEventDao()
        return dao.getLast24Hours().map(::compute)
    }

    private fun compute(events: List<ContextEvent>): DecisionStabilityStats {
        if (events.isEmpty()) {
            return DecisionStabilityStats(
                total = 0,
                ruleBasedRate = 1f,
                personalizationRate = 0f,
                llmAssistedRate = 0f,
                summaryText = "No recent decisions yet."
            )
        }

        val total = events.size
        val llmCount = events.count { it.llmUsed }
        val personalizationCount = events.count { !it.llmUsed && it.personalizationApplied }
        val ruleOnlyCount = (total - llmCount - personalizationCount).coerceAtLeast(0)

        val llmRate = llmCount.toFloat() / total.toFloat()
        val personalizationRate = personalizationCount.toFloat() / total.toFloat()
        val ruleRate = ruleOnlyCount.toFloat() / total.toFloat()

        return DecisionStabilityStats(
            total = total,
            ruleBasedRate = ruleRate,
            personalizationRate = personalizationRate,
            llmAssistedRate = llmRate,
            summaryText = "${(ruleRate * 100f).toInt()}% rule-based, " +
                "${(personalizationRate * 100f).toInt()}% personalized, " +
                "${(llmRate * 100f).toInt()}% LLM-assisted"
        )
    }
}
