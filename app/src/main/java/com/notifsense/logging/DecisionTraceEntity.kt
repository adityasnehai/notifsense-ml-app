package com.notifsense.logging

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "decision_traces")
data class DecisionTraceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val appPackage: String,
    val category: String,
    val importance: Int,
    val isOngoing: Boolean,
    val rawContextScoresJson: String,
    val rawContextLabel: String,
    val smoothedContextLabel: String,
    val smoothedConfidence: Float,
    val ruleTriggered: String,
    val ruleDecision: String,
    val personalizationApplied: Boolean,
    val personalizationBiasScore: Float,
    val finalDecision: String,
    val explanation: String,
    val schedulerIntervalMillis: Long,
    val deviceStateJson: String,
    val activityState: String,
    val inferenceLatencyMs: Long,
    val smoothingLatencyMs: Long,
    val llmUsed: Boolean,
    val llmLatencyMs: Long,
    val llmDecision: String?,
    val llmReason: String?
)
