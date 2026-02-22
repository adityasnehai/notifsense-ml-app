package com.notifsense.notifications

data class NotificationData(
    val packageName: String,
    val category: String,
    val importance: Int,
    val isOngoing: Boolean,
    val timestamp: Long,
    val channelId: String?
)
