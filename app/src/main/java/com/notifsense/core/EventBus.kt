package com.notifsense.core

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class NotifSenseEventType {
    NOTIFICATION_POSTED,
    ACTIVITY_CHANGED,
    SCREEN_ON,
    SCREEN_OFF,
    CHARGING_CHANGED
}

data class NotifSenseEvent(
    val type: NotifSenseEventType,
    val timestamp: Long = System.currentTimeMillis()
)

object EventBus {
    private val _events = MutableSharedFlow<NotifSenseEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<NotifSenseEvent> = _events.asSharedFlow()

    fun publish(type: NotifSenseEventType) {
        _events.tryEmit(NotifSenseEvent(type = type))
    }
}
