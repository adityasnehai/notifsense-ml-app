package com.notifsense.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.notifsense.data.entity.ContextEvent
import kotlinx.coroutines.flow.Flow

@Dao
interface ContextEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(event: ContextEvent)

    @Query(
        """
        SELECT * FROM context_events
        WHERE timestamp >= (strftime('%s','now') - 86400) * 1000
        ORDER BY timestamp DESC
        """
    )
    fun getLast24Hours(): Flow<List<ContextEvent>>

    @Query("SELECT * FROM context_events ORDER BY timestamp DESC")
    fun getAll(): Flow<List<ContextEvent>>

    @Query("SELECT * FROM context_events WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ContextEvent?

    @Query("SELECT * FROM context_events ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ContextEvent>

    @Query("SELECT * FROM context_events WHERE timestamp >= :fromTimestamp ORDER BY timestamp DESC")
    suspend fun getSince(fromTimestamp: Long): List<ContextEvent>

    @Query("DELETE FROM context_events")
    suspend fun clearAll()
}
