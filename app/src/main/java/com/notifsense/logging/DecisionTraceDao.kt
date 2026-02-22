package com.notifsense.logging

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface DecisionTraceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrace(entity: DecisionTraceEntity)

    @Query("SELECT * FROM decision_traces ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentTraces(limit: Int): List<DecisionTraceEntity>

    @Query(
        """
        SELECT * FROM decision_traces
        WHERE appPackage = :appPackage
        ORDER BY ABS(timestamp - :timestamp) ASC
        LIMIT 1
        """
    )
    suspend fun getNearestTrace(timestamp: Long, appPackage: String): DecisionTraceEntity?

    @Query("DELETE FROM decision_traces")
    suspend fun clearAll()

    @Query("SELECT finalDecision AS name, COUNT(*) AS count FROM decision_traces GROUP BY finalDecision")
    suspend fun getDecisionCounts(): List<KeyCountRow>

    @Query(
        """
        SELECT appPackage AS name, COUNT(*) AS count
        FROM decision_traces
        WHERE finalDecision = 'SUPPRESS'
        GROUP BY appPackage
        ORDER BY count DESC
        LIMIT :limit
        """
    )
    suspend fun getTopSuppressedApps(limit: Int): List<KeyCountRow>

    @Query(
        """
        SELECT smoothedContextLabel AS name, COUNT(*) AS count
        FROM decision_traces
        GROUP BY smoothedContextLabel
        ORDER BY count DESC
        LIMIT :limit
        """
    )
    suspend fun getMostCommonContexts(limit: Int): List<KeyCountRow>

    @Query("SELECT AVG(smoothedConfidence) FROM decision_traces")
    suspend fun getAverageConfidence(): Double?

    @Query("SELECT AVG(inferenceLatencyMs) FROM decision_traces")
    suspend fun getAverageInferenceLatency(): Double?
}

data class KeyCountRow(
    val name: String,
    val count: Int
)
