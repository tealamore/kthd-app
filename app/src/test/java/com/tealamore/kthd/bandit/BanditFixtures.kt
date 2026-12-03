package com.tealamore.kthd.bandit

import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.Observation
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.network.BanditSyncPayload
import com.tealamore.kthd.network.DecisionPayload
import com.tealamore.kthd.network.DecisionResponse
import com.tealamore.kthd.network.FakeTaskApiService
import com.tealamore.kthd.network.RewardPayload
import com.tealamore.kthd.network.RewardResponse
import java.io.IOException
import kotlin.random.Random

/** The worked example from CONTRACT.md (*Bandit Model*). */
object ContractExample {
    val policy = Policy(
        policyVersion = 1,
        alpha = 0.5,
        minProbability = 0.1,
        maxProbability = 0.9,
        noiseVariance = 1.0,
        features = FeatureSpec(appTypes = listOf("SOCIAL", "GAME")),
        reward = RewardWeights(screenLocked = 1.0 / 3, appClosed = 1.0 / 3, timeToClose = 1.0 / 3)
    )

    const val P = 8

    fun diagonal(value: Double): List<List<Double>> = List(P) { i -> List(P) { j -> if (i == j) value else 0.0 } }

    val global = Bandit(version = 42, precision = diagonal(2.0), eta = listOf(0.2, 0.0, 0.0, 0.0, 0.4, 0.2, -0.2, 0.4))
    val participant = Bandit(version = 7, precision = diagonal(4.0), eta = listOf(0.0, 0.0, 0.0, 0.0, -1.6, 0.0, 0.0, 0.4))

    val bandits = Bandits(policy, global, participant)
    val globalOnly = Bandits(policy, global, null)

    /** π for `SOCIAL`, focused task. */
    const val PROBABILITY = 0.553035
    const val GLOBAL_ONLY_PROBABILITY = 0.658454
}

fun observation(
    contextId: String = "ctx-1",
    appType: String = "SOCIAL",
    focusedTask: Boolean = true,
    notify: Boolean = true,
    source: DecisionSource = DecisionSource.LOCAL,
    timestamp: Long = 1_700_000_000_000L,
    screenLocked: Boolean? = true,
    appClosed: Boolean? = true,
    timeToClose: Int? = 45,
    status: ObservationStatus = ObservationStatus.PENDING_SYNC,
    windowStartedAt: Long = timestamp,
    notificationShown: Boolean? = notify
) = Observation(
    contextId = contextId,
    taskId = 101,
    appType = appType,
    continuousDuration = 64,
    focusedTask = focusedTask,
    switchCount = 3,
    timestamp = timestamp,
    decisionSource = source,
    notify = notify,
    probability = 0.5,
    globalVersion = null,
    participantVersion = null,
    policyVersion = 1,
    notificationShown = notificationShown,
    screenLocked = screenLocked,
    appClosed = appClosed,
    timeToClose = timeToClose,
    status = status,
    targetPackage = TARGET_PACKAGE,
    windowStartedAt = windowStartedAt
)

const val TARGET_PACKAGE = "com.example.social"

/** Always returns [value] from [nextDouble], so local decisions are predictable. */
class FixedRandom(var value: Double) : Random() {
    override fun nextBits(bitCount: Int): Int = 0
    override fun nextDouble(): Double = value
}

/** A backend that is offline until a test says otherwise, and records every direct call. */
class FakeBanditBackend : FakeTaskApiService() {
    val decisions = mutableListOf<DecisionPayload>()
    val rewards = mutableListOf<RewardPayload>()
    val syncs = mutableListOf<BanditSyncPayload>()

    var onDecision: suspend (DecisionPayload) -> DecisionResponse = { throw IOException("offline") }
    var onReward: suspend (RewardPayload) -> RewardResponse = { throw IOException("offline") }
    var onSync: suspend (BanditSyncPayload) -> Bandits = { throw IOException("offline") }

    override suspend fun requestDecision(payload: DecisionPayload, idempotencyKey: String): DecisionResponse {
        decisions += payload
        return onDecision(payload)
    }

    override suspend fun sendReward(payload: RewardPayload, idempotencyKey: String): RewardResponse {
        rewards += payload
        return onReward(payload)
    }

    override suspend fun syncBandits(payload: BanditSyncPayload, idempotencyKey: String): Bandits {
        syncs += payload
        return onSync(payload)
    }
}
