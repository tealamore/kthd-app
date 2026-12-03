package com.tealamore.kthd.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One intervention opportunity: the context, the decision made for it, and (once the 5-minute
 * window is over) its reward. Kept until the backend has it, so offline work can be synced.
 *
 * The reward window's progress is stored here too (`window_*`), so the window survives the app
 * being killed or the phone restarting: see [com.tealamore.kthd.bandit.RewardWindowRecovery].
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
    /** Policy the decision was made under (null for a local decision made without any bandits). */
    @ColumnInfo(name = "policy_version") val policyVersion: Long?,
    /** Whether a notification was actually shown (null until known). False if the decision was
     *  not to notify, or if Android blocked it (e.g. notification permission denied). */
    @ColumnInfo(name = "notification_shown") val notificationShown: Boolean? = null,
    @ColumnInfo(name = "screen_locked") val screenLocked: Boolean? = null,
    @ColumnInfo(name = "app_closed") val appClosed: Boolean? = null,
    @ColumnInfo(name = "time_to_close") val timeToClose: Int? = null,
    @ColumnInfo(name = "status") val status: ObservationStatus = ObservationStatus.AWAITING_REWARD,
    /** The app the participant was using when the threshold was hit; "closed" means leaving it. */
    @ColumnInfo(name = "target_package") val targetPackage: String,
    /** When the 5-minute reward window started. */
    @ColumnInfo(name = "window_started_at") val windowStartedAt: Long,
    // Progress so far. Only ever moves one way (see ObservationDao.mergeWindowProgress).
    @ColumnInfo(name = "window_screen_locked") val windowScreenLocked: Boolean = false,
    @ColumnInfo(name = "window_app_closed") val windowAppClosed: Boolean = false,
    @ColumnInfo(name = "window_time_to_close") val windowTimeToClose: Int = REWARD_WINDOW_SEC,
    /** Everything up to this time has been accounted for in the progress above. */
    @ColumnInfo(name = "window_checked_at") val windowCheckedAt: Long = windowStartedAt,
    /** Part of the window was reconstructed from Android's usage history rather than watched live. */
    @ColumnInfo(name = "window_recovered") val windowRecovered: Boolean = false
) {
    val hasReward: Boolean get() = screenLocked != null && appClosed != null && timeToClose != null

    val windowEndsAt: Long get() = windowStartedAt + REWARD_WINDOW_MS

    companion object {
        const val REWARD_WINDOW_SEC = 300
        const val REWARD_WINDOW_MS = REWARD_WINDOW_SEC * 1000L
    }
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
