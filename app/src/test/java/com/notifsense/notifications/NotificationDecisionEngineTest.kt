package com.notifsense.notifications

import android.app.NotificationManager
import com.notifsense.core.ContextPrediction
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationDecisionEngineTest {

    @Test
    fun sleepingLowImportance_isSuppressed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.SLEEPING,
            notificationData = notification(
                importance = NotificationManager.IMPORTANCE_LOW
            )
        )

        assertEquals(NotificationDecision.SUPPRESS, decision)
    }

    @Test
    fun sleepingHighImportance_isAllowed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.SLEEPING,
            notificationData = notification(
                importance = NotificationManager.IMPORTANCE_HIGH
            )
        )

        assertEquals(NotificationDecision.ALLOW, decision)
    }

    @Test
    fun inMeetingSocialApp_isSuppressed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.IN_MEETING,
            notificationData = notification(
                packageName = "com.whatsapp"
            )
        )

        assertEquals(NotificationDecision.SUPPRESS, decision)
    }

    @Test
    fun inMeetingNonSocialApp_isAllowed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.IN_MEETING,
            notificationData = notification(
                packageName = "com.example.calendar"
            )
        )

        assertEquals(NotificationDecision.ALLOW, decision)
    }

    @Test
    fun walkingDefaultImportance_isDelayed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.WALKING,
            notificationData = notification(
                importance = NotificationManager.IMPORTANCE_DEFAULT
            )
        )

        assertEquals(NotificationDecision.DELAY, decision)
    }

    @Test
    fun walkingHighImportance_isAllowed() {
        val decision = NotificationDecisionEngine.decide(
            contextPrediction = ContextPrediction.WALKING,
            notificationData = notification(
                importance = NotificationManager.IMPORTANCE_HIGH
            )
        )

        assertEquals(NotificationDecision.ALLOW, decision)
    }

    private fun notification(
        packageName: String = "com.example.app",
        category: String = "misc",
        importance: Int = NotificationManager.IMPORTANCE_DEFAULT,
        isOngoing: Boolean = false
    ): NotificationData {
        return NotificationData(
            packageName = packageName,
            category = category,
            importance = importance,
            isOngoing = isOngoing,
            timestamp = 0L,
            channelId = null
        )
    }
}
