package com.tealamore.kthd.bandit

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.BanditSnapshot
import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.Observation
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.network.ApiClient
import com.tealamore.kthd.network.BanditSyncPayload
import com.tealamore.kthd.network.DecisionPayload
import com.tealamore.kthd.network.DecisionRecord
import com.tealamore.kthd.network.ObservationPayload
import com.tealamore.kthd.network.RequestSyncManager
import com.tealamore.kthd.network.RewardPayload
import com.tealamore.kthd.network.RewardRecord
import com.tealamore.kthd.network.TaskApiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** What the phone knows about a context when the usage threshold is hit. */
data class ContextInput(
    val taskId: Long,
    val appType: String,
    val continuousDuration: Long,
    val focusedTask: Boolean,
    val switchCount: Int
)

data class Decision(
    val contextId: String,
    val notify: Boolean,
    val probability: Double,
    val source: DecisionSource
)

/**
 * The resilient bandit (see CONTRACT.md):
 *
 * - [decide] asks the backend with `POST /decision`. If that fails, the phone decides itself
 *   from its local bandits, with the same Thompson sampling policy.
 * - [onRewardObserved] sends the reward of a backend decision to `POST /reward`. The reward of a
 *   local decision, or one `/reward` couldn't deliver, is applied to the local bandits instead
 *   and uploaded with the next sync.
 * - [sync] uploads those offline observations with `POST /bandit/sync` and stores the bandits
 *   the backend returns. It runs after every successful decision or reward, whenever a reward
 *   is applied locally, and in the background (with backoff) while observations are pending.
 *
 * None of these calls are queued or resent: a failure means falling back to the local bandits.
 */
class ResilientBandit(
    context: Context,
    private val db: AppDatabase,
    private val api: () -> TaskApiService = { ApiClient.service },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val decisionTimeoutMs: Long = DECISION_TIMEOUT_MS,
    private val requestTimeoutMs: Long = REQUEST_TIMEOUT_MS,
    private val scheduleBackgroundSync: (Context) -> Unit = BanditSyncWorker::schedule,
    private val triggerQueueSync: Boolean = true
) {
    private val appContext = context.applicationContext
    private val observations = db.observationDao()
    private val snapshots = db.banditSnapshotDao()
    private val gson = ApiClient.gson
    private val syncMutex = Mutex()

    /**
     * Decides whether to notify for a context and records it. Returns null (and records nothing)
     * if the participant hasn't consented or deleted their data meanwhile.
     */
    suspend fun decide(input: ContextInput): Decision? {
        if (!ConsentManager.hasConsented(appContext)) return null
        val generation = ConsentManager.dataGeneration(appContext)

        val payload = DecisionPayload(
            contextId = UUID.randomUUID().toString(),
            taskId = input.taskId,
            deviceId = ApiClient.getDeviceId(appContext),
            appType = input.appType,
            continuousDuration = input.continuousDuration,
            focusedTask = input.focusedTask,
            switchCount = input.switchCount,
            timestamp = clock()
        )
        val key = UUID.randomUUID().toString()
        val result = callDirect(decisionTimeoutMs) {
            api().requestDecision(payload, key).also {
                if (it.probability !in 0.0..1.0) throw IllegalStateException("probability ${it.probability} is not in [0, 1]")
            }
        }

        val response = result.getOrNull()
        val observation = if (response != null) {
            payload.toObservation(DecisionSource.BACKEND, response.notify, response.probability, response.globalVersion, response.participantVersion)
        } else {
            report(DECISION, "POST /decision", key, payload, result.exceptionOrNull()!!)
            val local = loadLocalBandits(observations.getPendingSync())
            val probability = local?.notifyProbability(input.appType, input.focusedTask) ?: BanditMath.NO_BANDITS_PROBABILITY
            payload.toObservation(
                DecisionSource.LOCAL,
                notify = random.nextDouble() < probability,
                probability = probability,
                globalVersion = local?.snapshot?.global?.version,
                participantVersion = local?.snapshot?.participant?.version
            )
        }

        if (!saveIfCurrent(generation) { observations.insert(observation) }) return null
        Log.d(TAG, "Decision ${observation.contextId}: notify=${observation.notify} p=${observation.probability} (${observation.decisionSource})")
        if (response != null) requestSync()
        return Decision(observation.contextId, observation.notify, observation.probability, observation.decisionSource)
    }

    /** Called when the 5-minute reward window of a context ends. */
    suspend fun onRewardObserved(contextId: String, screenLocked: Boolean, appClosed: Boolean, timeToCloseSec: Int) {
        if (!ConsentManager.hasConsented(appContext)) return
        val generation = ConsentManager.dataGeneration(appContext)
        val observation = observations.get(contextId) ?: return
        if (observation.status != ObservationStatus.AWAITING_REWARD) return
        val rewarded = observation.copy(screenLocked = screenLocked, appClosed = appClosed, timeToClose = timeToCloseSec)

        // A local decision's reward never goes to /reward: the backend learns it from the sync.
        if (observation.decisionSource == DecisionSource.BACKEND) {
            val payload = RewardPayload(
                deviceId = ApiClient.getDeviceId(appContext),
                contextId = contextId,
                taskId = observation.taskId,
                screenLocked = screenLocked,
                appClosed = appClosed,
                timeToClose = timeToCloseSec
            )
            val key = UUID.randomUUID().toString()
            val result = callDirect(requestTimeoutMs) { api().sendReward(payload, key) }
            if (result.isSuccess) {
                if (saveIfCurrent(generation) { observations.update(rewarded.copy(status = ObservationStatus.DONE)) }) {
                    requestSync()
                }
                return
            }
            report(REWARD, "POST /reward", key, payload, result.exceptionOrNull()!!)
        }

        if (saveIfCurrent(generation) { observations.update(rewarded.copy(status = ObservationStatus.PENDING_SYNC)) }) {
            requestSync()
        }
    }

    /** Starts a [sync] without waiting for it. */
    fun requestSync() {
        scope.launch { sync() }
    }

    /**
     * Uploads pending observations (if any) and stores the bandits the backend returns. Returns
     * whether the backend accepted the sync. On failure, pending observations stay pending and a
     * background retry is scheduled.
     */
    suspend fun sync(): Boolean = syncMutex.withLock {
        if (!ConsentManager.hasConsented(appContext)) return@withLock true
        val generation = ConsentManager.dataGeneration(appContext)
        settleAbandonedObservations(generation)

        val pending = observations.getPendingSync()
        val payload = BanditSyncPayload(
            deviceId = ApiClient.getDeviceId(appContext),
            observations = pending.map { it.toPayload() },
            localBandits = if (pending.isEmpty()) null else loadLocalBandits(pending)?.toPayload()
        )
        val key = UUID.randomUUID().toString()
        val result = callDirect(requestTimeoutMs) { api().syncBandits(payload, key).also { it.validate() } }

        val bandits = result.getOrElse { error ->
            report(BANDIT_SYNC, "POST /bandit/sync", key, payload, error)
            if (pending.isNotEmpty()) scheduleBackgroundSync(appContext)
            return@withLock false
        }

        saveIfCurrent(generation) {
            snapshots.save(BanditSnapshot(banditsJson = gson.toJson(bandits), receivedAt = clock()))
            // Only what was sent is done. A row that changed since (e.g. a late reward arrived
            // for an abandoned observation) stays pending and goes in the next sync.
            val done = pending.filter { observations.get(it.contextId) == it }.map { it.contextId }
            if (done.isNotEmpty()) observations.markDone(done)
            observations.deleteDoneBefore(clock() - DONE_RETENTION_MS)
        }
        Log.d(TAG, "Synced ${pending.size} observation(s)")
        true
    }

    /** For [BanditSyncWorker]: whether there's nothing left to retry. */
    suspend fun syncFinished(): Boolean = sync() || observations.getPendingSync().isEmpty()

    /** The local bandits, or null if none were ever downloaded (or the stored copy is unusable). */
    suspend fun loadLocalBandits(pending: List<Observation>): LocalBandits? {
        val json = snapshots.get()?.banditsJson ?: return null
        return try {
            LocalBandits.build(gson.fromJson(json, Bandits::class.java).also { it.validate() }, pending)
        } catch (e: Exception) {
            Log.e(TAG, "Stored bandits are unusable", e)
            null
        }
    }

    /**
     * An observation still waiting for its reward long after the 5-minute window ended will
     * never get one (e.g. the service was stopped). A local decision is then synced without a
     * reward; the backend already has a backend decision, so there's nothing to send.
     */
    private suspend fun settleAbandonedObservations(generation: Int) {
        val abandoned = observations.getAwaitingRewardBefore(clock() - ABANDONED_AFTER_MS)
        if (abandoned.isEmpty()) return
        saveIfCurrent(generation) {
            for (observation in abandoned) {
                val status = if (observation.decisionSource == DecisionSource.LOCAL) ObservationStatus.PENDING_SYNC else ObservationStatus.DONE
                observations.update(observation.copy(status = status))
            }
        }
    }

    /** Runs [block] in a transaction unless consent was withdrawn or data deleted since [generation]. */
    private suspend fun saveIfCurrent(generation: Int, block: suspend () -> Unit): Boolean =
        db.withTransaction {
            if (!ConsentManager.hasConsented(appContext) || ConsentManager.dataGeneration(appContext) != generation) {
                false
            } else {
                block()
                true
            }
        }

    private suspend fun report(requestType: String, endpoint: String, key: String, body: Any, error: Throwable) {
        Log.w(TAG, "$endpoint failed; using local bandits", error)
        if (!RequestSyncManager.shouldReportDirectFailure(error)) return
        if (!ConsentManager.hasConsented(appContext)) return
        RequestSyncManager.reportDirectFailure(
            appContext, requestType, endpoint, key, gson.toJson(body), error, db, triggerQueueSync
        )
    }

    /** A direct call with a hard deadline. Timeouts surface as [SocketTimeoutException]. */
    private suspend fun <T> callDirect(timeoutMs: Long, block: suspend () -> T): Result<T> =
        try {
            Result.success(withTimeout(timeoutMs) { block() })
        } catch (e: TimeoutCancellationException) {
            Result.failure(SocketTimeoutException("No response within ${timeoutMs}ms"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private fun DecisionPayload.toObservation(
        source: DecisionSource,
        notify: Boolean,
        probability: Double,
        globalVersion: Long?,
        participantVersion: Long?
    ) = Observation(
        contextId = contextId,
        taskId = taskId,
        appType = appType,
        continuousDuration = continuousDuration,
        focusedTask = focusedTask,
        switchCount = switchCount,
        timestamp = timestamp,
        decisionSource = source,
        notify = notify,
        probability = probability,
        globalVersion = globalVersion,
        participantVersion = participantVersion
    )

    private fun Observation.toPayload() = ObservationPayload(
        contextId = contextId,
        taskId = taskId,
        appType = appType,
        continuousDuration = continuousDuration,
        focusedTask = focusedTask,
        switchCount = switchCount,
        timestamp = timestamp,
        decision = DecisionRecord(decisionSource.wireName, notify, probability, globalVersion, participantVersion),
        reward = if (hasReward) RewardRecord(screenLocked!!, appClosed!!, timeToClose!!) else null
    )

    companion object {
        private const val TAG = "ResilientBandit"
        const val DECISION_TIMEOUT_MS = 3_000L
        const val REQUEST_TIMEOUT_MS = 10_000L
        val ABANDONED_AFTER_MS = TimeUnit.MINUTES.toMillis(10)
        private val DONE_RETENTION_MS = TimeUnit.DAYS.toMillis(7)

        // `request_type` values in error reports (CONTRACT.md, *Report Error*).
        const val DECISION = "DECISION"
        const val REWARD = "REWARD"
        const val BANDIT_SYNC = "BANDIT_SYNC"

        @Volatile
        private var instance: ResilientBandit? = null

        fun get(context: Context): ResilientBandit =
            instance ?: synchronized(this) {
                instance ?: ResilientBandit(context, AppDatabase.getDatabase(context)).also { instance = it }
            }
    }
}
