package com.tealamore.kthd.bandit

import com.tealamore.kthd.data.Observation
import com.tealamore.kthd.network.LocalBanditPayload
import com.tealamore.kthd.network.LocalBanditsPayload

/**
 * The phone's working copy of the bandits: the last downloaded [snapshot] with the rewards of the
 * observations still pending sync applied on top. Rebuilt from those two whenever it's needed, so
 * it is always consistent with what the backend has and hasn't seen.
 */
class LocalBandits private constructor(
    val snapshot: Bandits,
    private val global: Posterior,
    private val participant: Posterior?
) {
    val policy: Policy get() = snapshot.policy

    fun notifyProbability(appType: String, focusedTask: Boolean): Double =
        BanditMath.notifyProbability(
            policy, global, participant, BanditMath.encodeContext(policy.features, appType, focusedTask)
        )

    /** The local copies as sent in `/bandit/sync`, for the backend to check. */
    fun toPayload(): LocalBanditsPayload = LocalBanditsPayload(
        policyVersion = policy.policyVersion,
        global = LocalBanditPayload(snapshot.global.version, global.precisionRows(), global.etaList()),
        participant = snapshot.participant?.let { base ->
            participant?.let { LocalBanditPayload(base.version, it.precisionRows(), it.etaList()) }
        }
    )

    companion object {
        /**
         * Applies every reward among [pending] to both bandits (only the global one if there is no
         * participant bandit yet), as the backend will when it receives them.
         */
        fun build(snapshot: Bandits, pending: List<Observation>): LocalBandits {
            val policy = snapshot.policy
            val global = Posterior.of(snapshot.global)
            val participant = snapshot.participant?.let { Posterior.of(it) }
            for (observation in pending) {
                if (!observation.hasReward) continue
                val s = BanditMath.encodeContext(policy.features, observation.appType, observation.focusedTask)
                val x = BanditMath.features(s, if (observation.notify) 1 else 0)
                val r = BanditMath.reward(
                    policy.reward, observation.screenLocked!!, observation.appClosed!!, observation.timeToClose!!
                )
                global.applyReward(x, r, policy.noiseVariance)
                participant?.applyReward(x, r, policy.noiseVariance)
            }
            return LocalBandits(snapshot, global, participant)
        }
    }
}
