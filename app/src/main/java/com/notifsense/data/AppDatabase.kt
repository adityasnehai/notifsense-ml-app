package com.notifsense.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.notifsense.data.dao.ContextEventDao
import com.notifsense.data.entity.ContextEvent
import com.notifsense.logging.DecisionTraceDao
import com.notifsense.logging.DecisionTraceEntity

@Database(
    entities = [FeedbackEntity::class, DecisionTraceEntity::class, ContextEvent::class],
    version = 7,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun feedbackDao(): FeedbackDao
    abstract fun decisionTraceDao(): DecisionTraceDao
    abstract fun contextEventDao(): ContextEventDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "notifsense.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
