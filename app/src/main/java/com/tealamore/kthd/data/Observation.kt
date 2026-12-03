package com.tealamore.kthd.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One intervention opportunity: the context, the decision made for it, and (once the 5-minute
 * window is over) its reward. Kept until the backend has it, so offline work can be synced.
 */
@Entity(tableName = "observations")
data class Observation(
    @PrimaryKey @ColumnInfo(name = "context_id") val contextId: String,
    @ColumnInfo(name = "task_id") val taskId: Long,
    @ColumnInfo(name = "app_type") val appType: String,
    @ColumnInfo(name = "continuous_duration") val continuousDuration: Long,
    @ColumnInfo(name = "focused_task") val focusedTask: Boolean,
    @ColumnInfo(name = "switch_count") val switchCount: Int,
    @ColumnInfo(name = "timestamp") val timestamp: Long,
    @ColumnInfo(name = "decision_source") val decisionSource: DecisionSource,
    @ColumnInfo(name = "notify") val notify: Boolean,
    @ColumnInfo(name = "probability") val probability: Double,
    @ColumnInfo(name = "global_version") val globalVersion: Long?,
    @ColumnInfo(name = "participant_version") val participantVersion: Long?,
    @ColumnInfo(name = "screen_locked") val screenLocked: Boolean? = null,
    @ColumnInfo(name = "app_closed") val appClosed: Boolean? = null,
    @ColumnInfo(name = "time_to_close") val timeToClose: Int? = null,
    @ColumnInfo(name = "status") val status: ObservationStatus = ObservationStatus.AWAITING_REWARD
) {
    val hasReward: Boolean get() = screenLocked != null && appClosed != null && timeToClose != null
}

enum class DecisionSource(val wireName: String) {
    /** Made on the phone because `/decision` failed. */
    LOCAL("local"),
    /** Returned by `/decision`. */
    BACKEND("backend")
}

enum class ObservationStatus {
    /** Decision made; the 5-minute reward window is still running. */
    AWAITING_REWARD,
    /** The backend doesn't have this yet: it goes in the next `/bandit/sync`. */
    PENDING_SYNC,
    /** The backend has the decision and, if there was one, the reward. */
    DONE
}
