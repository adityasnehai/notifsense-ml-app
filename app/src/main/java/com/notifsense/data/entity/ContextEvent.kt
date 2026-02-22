package com.notifsense.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "context_events")
data class ContextEvent(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val appPackage: String,
    val activityLabel: String,
    val confidence: Float,
    val decision: String,
    val llmUsed: Boolean,
    val personalizationApplied: Boolean,
    val safetyGuardState: String,
    val ruleTriggered: String?,
    val confidenceBreakdown: String?,
    val llmReasonShort: String?
)
