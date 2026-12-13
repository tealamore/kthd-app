package com.tealamore.kthd.network

import com.google.gson.annotations.SerializedName

/** Body of `POST /decision`. */
data class DecisionPayload(
    @SerializedName("context_id") val contextId: String,
    @SerializedName("task_id") val taskId: Long,
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("app_type") val appType: String,
    @SerializedName("continuous_duration") val continuousDuration: Long,
    @SerializedName("focused_task") val focusedTask: Boolean,
    @SerializedName("switch_count") val switchCount: Int,
    @SerializedName("timestamp") val timestamp: Long
)

data class DecisionResponse(
    @SerializedName("notify") val notify: Boolean,
    @SerializedName("probability") val probability: Double,
    @SerializedName("global_version") val globalVersion: Long?,
    @SerializedName("participant_version") val participantVersion: Long?,
    @SerializedName("policy_version") val policyVersion: Long?
)

/** Body of `POST /bandit/sync`. */
data class BanditSyncPayload(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("observations") val observations: List<ObservationPayload>,
    @SerializedName("local_bandits") val localBandits: LocalBanditsPayload?
)

data class ObservationPayload(
    @SerializedName("context_id") val contextId: String,
    @SerializedName("task_id") val taskId: Long,
    @SerializedName("app_type") val appType: String,
    @SerializedName("continuous_duration") val continuousDuration: Long,
    @SerializedName("focused_task") val focusedTask: Boolean,
    @SerializedName("switch_count") val switchCount: Int,
    @SerializedName("timestamp") val timestamp: Long,
    @SerializedName("decision") val decision: DecisionRecord,
    @SerializedName("reward") val reward: RewardRecord?
)

data class DecisionRecord(
    /** `"local"` or `"backend"`. */
    @SerializedName("source") val source: String,
    @SerializedName("notify") val notify: Boolean,
    @SerializedName("probability") val probability: Double,
    @SerializedName("global_version") val globalVersion: Long?,
    @SerializedName("participant_version") val participantVersion: Long?,
    @SerializedName("policy_version") val policyVersion: Long?,
    @SerializedName("notification_shown") val notificationShown: Boolean?
)

data class RewardRecord(
    @SerializedName("screen_locked") val screenLocked: Boolean,
    @SerializedName("app_closed") val appClosed: Boolean,
    @SerializedName("time_to_close") val timeToClose: Int,
    @SerializedName("window_started_at") val windowStartedAt: Long,
    @SerializedName("window_recovered") val windowRecovered: Boolean
)

/** The phone's local bandits, sent with a sync so the backend can check the phone's arithmetic. */
data class LocalBanditsPayload(
    @SerializedName("policy_version") val policyVersion: Long,
    @SerializedName("global") val global: LocalBanditPayload?,
    @SerializedName("participant") val participant: LocalBanditPayload?
)

data class LocalBanditPayload(
    @SerializedName("base_version") val baseVersion: Long,
    @SerializedName("precision") val precision: List<List<Double>>,
    @SerializedName("eta") val eta: List<Double>
)

data class ConsentPayload(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("consented") val consented: Boolean,
    @SerializedName("consent_time_utc") val consentTimeUtc: String
)

data class ConsentResponse(
    @SerializedName("success") val success: Boolean = true
)

data class RewardPayload(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("context_id") val contextId: String,
    @SerializedName("task_id") val taskId: Long,
    @SerializedName("screen_locked") val screenLocked: Boolean,
    @SerializedName("app_closed") val appClosed: Boolean,
    @SerializedName("time_to_close") val timeToClose: Int,
    @SerializedName("notification_shown") val notificationShown: Boolean?,
    @SerializedName("window_started_at") val windowStartedAt: Long,
    @SerializedName("window_recovered") val windowRecovered: Boolean
)

data class RewardResponse(
    @SerializedName("success") val success: Boolean = true
)

data class DeleteParticipantPayload(
    @SerializedName("device_id") val deviceId: String
)

data class DeleteParticipantResponse(
    @SerializedName("success") val success: Boolean = true
)

/**
 * Sent to `POST /error` when another request gets a non-2xx response, so developers can be
 * alerted. See CONTRACT.md for when reports are generated.
 */
data class ErrorReportPayload(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("request_type") val requestType: String,
    @SerializedName("endpoint") val endpoint: String,
    @SerializedName("idempotency_key") val idempotencyKey: String,
    @SerializedName("http_status") val httpStatus: Int?,
    @SerializedName("error_type") val errorType: String,
    @SerializedName("error_message") val errorMessage: String?,
    @SerializedName("response_body") val responseBody: String?,
    @SerializedName("request_body") val requestBody: String,
    @SerializedName("attempts") val attempts: Int,
    @SerializedName("will_retry") val willRetry: Boolean,
    @SerializedName("occurred_at_utc") val occurredAtUtc: String
)

/** Body of `POST /task`: one completed task. */
data class TaskPayload(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("task_id") val taskId: Long,
    @SerializedName("task_name") val taskName: String,
    @SerializedName("focused_task") val focusedTask: Boolean,
    @SerializedName("started_at") val startedAt: Long,
    @SerializedName("completed_at") val completedAt: Long,
    /** Seconds each app category was in the foreground during the task. */
    @SerializedName("app_category_seconds") val appCategorySeconds: Map<String, Long>
)

data class TaskResponse(
    @SerializedName("success") val success: Boolean = true
)

data class ErrorReportResponse(
    @SerializedName("success") val success: Boolean = true
)
