package com.notifsense.notifications

import android.app.NotificationManager
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import android.util.Log
import com.notifsense.core.ContextEngine
import com.notifsense.core.EventBus
import com.notifsense.core.FeedbackUserAction
import com.notifsense.core.NotifSenseEventType
import com.notifsense.core.PersonalizationEngine
import com.notifsense.data.SettingsDataStore
import com.notifsense.logging.DecisionTraceLogger
import java.util.concurrent.ConcurrentHashMap

class NotifSenseNotificationListener : NotificationListenerService() {
    private val ranking = Ranking()
    private val activeNotificationState = ConcurrentHashMap<String, NotificationState>()

    override fun onCreate() {
        super.onCreate()
        PersonalizationEngine.initialize(applicationContext)
        DecisionTraceLogger.initialize(applicationContext)
        SettingsDataStore.initialize(applicationContext)
        NotificationDecisionEngine.initialize(applicationContext)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val statusBarNotification = sbn ?: return
        EventBus.publish(NotifSenseEventType.NOTIFICATION_POSTED)
        val notificationData = toNotificationData(statusBarNotification)
        val decision = NotificationDecisionEngine.evaluate(notificationData)
        val contextLabel = ContextEngine.getLatestContext().name
        activeNotificationState[statusBarNotification.key] = NotificationState(
            notificationData = notificationData,
            decision = decision,
            contextLabel = contextLabel,
            postedAt = System.currentTimeMillis()
        )

        when (decision) {
            NotificationDecision.ALLOW -> Unit
            NotificationDecision.DELAY -> delayNotification(statusBarNotification)
            NotificationDecision.SUPPRESS -> suppressNotification(statusBarNotification)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        handleNotificationRemoved(sbn, UNKNOWN_REASON)
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        handleNotificationRemoved(sbn, reason)
    }

    private fun handleNotificationRemoved(sbn: StatusBarNotification?, reason: Int) {
        val statusBarNotification = sbn ?: return
        val state = activeNotificationState.remove(statusBarNotification.key)
        val notificationData = state?.notificationData ?: toNotificationData(statusBarNotification)
        NotificationDecisionEngine.onNotificationRemoved(notificationData)

        if (state != null) {
            val action = resolveUserAction(state, reason)
            if (action != null) {
                PersonalizationEngine.recordFeedback(
                    contextLabel = state.contextLabel,
                    appPackage = notificationData.packageName,
                    category = notificationData.category,
                    decision = state.decision,
                    userAction = action,
                    timestamp = System.currentTimeMillis()
                )
            }
        }
    }

    private fun toNotificationData(sbn: StatusBarNotification): NotificationData {
        val hasRanking = currentRanking.getRanking(sbn.key, ranking)
        val importance = if (hasRanking) {
            ranking.importance
        } else {
            NotificationManager.IMPORTANCE_DEFAULT
        }

        return NotificationData(
            packageName = sbn.packageName,
            category = sbn.notification.category ?: "uncategorized",
            importance = importance,
            isOngoing = sbn.isOngoing,
            timestamp = sbn.postTime,
            channelId = sbn.notification.channelId
        )
    }

    private fun delayNotification(sbn: StatusBarNotification) {
        if (sbn.isOngoing) return

        runCatching {
            snoozeNotification(sbn.key, DELAY_DURATION_MILLIS)
        }.onFailure { throwable ->
            Log.w(TAG, "Failed to delay notification ${sbn.key}", throwable)
        }
    }

    private fun suppressNotification(sbn: StatusBarNotification) {
        runCatching {
            cancelNotification(sbn.key)
        }.onFailure { throwable ->
            Log.w(TAG, "Failed to suppress notification ${sbn.key}", throwable)
        }
    }

    private fun resolveUserAction(
        state: NotificationState,
        reason: Int
    ): FeedbackUserAction? {
        if (reason == REASON_LISTENER_CANCEL || reason == REASON_LISTENER_CANCEL_ALL) {
            return null
        }

        val elapsed = System.currentTimeMillis() - state.postedAt

        if (reason == REASON_CLICK) {
            return if (state.decision == NotificationDecision.DELAY &&
                elapsed <= QUICK_INTERACTION_WINDOW_MILLIS
            ) {
                FeedbackUserAction.QUICK_INTERACTION_AFTER_DELAY
            } else {
                FeedbackUserAction.ENGAGED
            }
        }

        if (state.decision == NotificationDecision.ALLOW &&
            elapsed <= QUICK_DISMISS_WINDOW_MILLIS &&
            (reason == REASON_CANCEL ||
                reason == REASON_CANCEL_ALL ||
                reason == REASON_APP_CANCEL ||
                reason == REASON_APP_CANCEL_ALL)
        ) {
            return FeedbackUserAction.DISMISSED
        }

        if (state.decision == NotificationDecision.SUPPRESS &&
            reason == REASON_APP_CANCEL
        ) {
            return FeedbackUserAction.APP_OPENED_AFTER_SUPPRESS
        }

        return null
    }

    private data class NotificationState(
        val notificationData: NotificationData,
        val decision: NotificationDecision,
        val contextLabel: String,
        val postedAt: Long
    )

    companion object {
        private const val TAG = "NotifSenseListener"
        private const val DELAY_DURATION_MILLIS = 5 * 60 * 1000L
        private const val QUICK_DISMISS_WINDOW_MILLIS = 20_000L
        private const val QUICK_INTERACTION_WINDOW_MILLIS = 120_000L
        private const val UNKNOWN_REASON = -1
    }
}
