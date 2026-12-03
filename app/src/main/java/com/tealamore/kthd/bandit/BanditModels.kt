package com.tealamore.kthd.bandit

import com.google.gson.annotations.SerializedName

/**
 * The bandits as the backend sends them in the `/bandit/sync` response. See the *Bandit Model*
 * section of CONTRACT.md for what every field means.
 */
data class Bandits(
    @SerializedName("policy") val policy: Policy,
    @SerializedName("global") val global: Bandit,
    @SerializedName("participant") val participant: Bandit?
)

data class Policy(
    @SerializedName("policy_version") val policyVersion: Long,
    @SerializedName("alpha") val alpha: Double,
    @SerializedName("min_probability") val minProbability: Double,
    @SerializedName("max_probability") val maxProbability: Double,
    @SerializedName("noise_variance") val noiseVariance: Double,
    @SerializedName("features") val features: FeatureSpec,
    @SerializedName("reward") val reward: RewardWeights
)

data class FeatureSpec(
    /** Categories that get a one-hot column, in column order. */
    @SerializedName("app_types") val appTypes: List<String>
)

data class RewardWeights(
    @SerializedName("screen_locked") val screenLocked: Double,
    @SerializedName("app_closed") val appClosed: Double,
    @SerializedName("time_to_close") val timeToClose: Double
)

/** A posterior in natural parameters: `precision` = Λ = Σ⁻¹ and `eta` = η = Λμ. */
data class Bandit(
    @SerializedName("version") val version: Long,
    @SerializedName("precision") val precision: List<List<Double>>,
    @SerializedName("eta") val eta: List<Double>
)

class InvalidBanditsException(message: String) : Exception(message)
