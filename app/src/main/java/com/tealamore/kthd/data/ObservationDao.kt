package com.tealamore.kthd.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ObservationDao {
    @Insert
    suspend fun insert(observation: Observation)

    @Update
    suspend fun update(observation: Observation)

    @Query("SELECT * FROM observations WHERE context_id = :contextId")
    suspend fun get(contextId: String): Observation?

    /** Observations to upload in the next `/bandit/sync`, oldest first. */
    @Query("SELECT * FROM observations WHERE status = 'PENDING_SYNC' ORDER BY timestamp ASC, context_id ASC")
    suspend fun getPendingSync(): List<Observation>

    @Query("SELECT * FROM observations WHERE status = 'AWAITING_REWARD' AND timestamp < :cutoffMs")
    suspend fun getAwaitingRewardBefore(cutoffMs: Long): List<Observation>

    @Query("UPDATE observations SET status = 'DONE' WHERE context_id IN (:contextIds)")
    suspend fun markDone(contextIds: List<String>)

    @Query("DELETE FROM observations WHERE status = 'DONE' AND timestamp < :cutoffMs")
    suspend fun deleteDoneBefore(cutoffMs: Long)

    @Query("SELECT * FROM observations ORDER BY timestamp DESC")
    suspend fun getAll(): List<Observation>

    @Query("SELECT * FROM observations ORDER BY timestamp DESC")
    fun getAllFlow(): Flow<List<Observation>>

    @Query("DELETE FROM observations")
    suspend fun deleteAll()
}
