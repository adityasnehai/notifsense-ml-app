package com.notifsense.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "feedback_events")
data class FeedbackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contextLabel: String,
    val appPackage: String,
    val category: String,
    val decision: String,
    val userAction: String,
    val timestamp: Long
)
