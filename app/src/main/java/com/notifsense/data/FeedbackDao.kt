package com.notifsense.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface FeedbackDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFeedback(entity: FeedbackEntity)

    @Query(
        """
        SELECT * FROM feedback_events
        WHERE contextLabel = :contextLabel AND appPackage = :appPackage
        ORDER BY timestamp DESC
        LIMIT :limit
        """
    )
    suspend fun getFeedbackForPair(
        contextLabel: String,
        appPackage: String,
        limit: Int
    ): List<FeedbackEntity>

    @Query("SELECT COUNT(*) FROM feedback_events")
    suspend fun getTotalFeedbackCount(): Int

    @Query(
        """
        SELECT appPackage
        FROM feedback_events
        GROUP BY appPackage
        ORDER BY COUNT(*) DESC
        LIMIT :limit
        """
    )
    suspend fun getTopAppPackages(limit: Int): List<String>

    @Query("DELETE FROM feedback_events")
    suspend fun clearAll()
}
