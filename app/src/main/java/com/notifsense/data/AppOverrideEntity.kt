package com.notifsense.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class AppOverrideType {
    ALLOW,
    SUPPRESS,
    AI_DEFAULT
}

@Entity(tableName = "app_overrides")
data class AppOverrideEntity(
    @PrimaryKey val packageName: String,
    val overrideType: String,
    val updatedAt: Long = System.currentTimeMillis()
)
