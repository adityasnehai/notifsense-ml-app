package com.notifsense.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.notifsense.R

object NotificationChannels {
    const val FOREGROUND_CHANNEL_ID = "notifsense_foreground_channel"

    fun ensureForegroundChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            FOREGROUND_CHANNEL_ID,
            "NotifSense Background Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps NotifSense context inference active in background"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun buildForegroundNotification(context: Context): Notification {
        ensureForegroundChannel(context)
        return NotificationCompat.Builder(context, FOREGROUND_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("NotifSense Active")
            .setContentText("On-device context and notification intelligence running")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
