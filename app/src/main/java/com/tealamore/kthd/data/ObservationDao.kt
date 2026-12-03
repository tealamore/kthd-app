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

    /** Observations whose reward window hasn't been finished yet. */
    @Query("SELECT * FROM observations WHERE status = 'AWAITING_REWARD' ORDER BY timestamp ASC")
    suspend fun getAwaitingReward(): List<Observation>

    /**
     * Records reward-window progress. Merged, never overwritten: once the screen was locked or the
     * app closed, it stays so; the earliest close time wins; the checked-up-to time only moves
     * forward. So the live monitor and recovery can both write without losing anything.
     */
    @Query(
        """
        UPDATE observations SET
            window_screen_locked = (window_screen_locked OR :screenLocked),
            window_app_closed = (window_app_closed OR :appClosed),
            window_time_to_close = MIN(window_time_to_close, :timeToClose),
            window_checked_at = MAX(window_checked_at, :checkedAt),
            window_recovered = (window_recovered OR :recovered)
        WHERE context_id = :contextId AND status = 'AWAITING_REWARD'
        """
    )
    suspend fun mergeWindowProgress(
        contextId: String, screenLocked: Boolean, appClosed: Boolean, timeToClose: Int, checkedAt: Long, recovered: Boolean
    )

    @Query("UPDATE observations SET notification_shown = :shown WHERE context_id = :contextId")
    suspend fun setNotificationShown(contextId: String, shown: Boolean)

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
