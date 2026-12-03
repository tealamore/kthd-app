package com.tealamore.kthd.bandit

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * The shared bandit math from CONTRACT.md (*Bandit Model*). The backend implements the same
 * formulas; both must produce the same probabilities for the same inputs.
 */
object BanditMath {

    /** Notify probability when the phone has never downloaded any bandits. */
    const val NO_BANDITS_PROBABILITY = 0.5

    /** Length of `s`: one column per listed app type, plus `focused_task`. */
    fun contextDimension(spec: FeatureSpec): Int = spec.appTypes.size + 1

    /** Length of `x(s, A)` and `θ`: `p = 2d + 2`. */
    fun parameterDimension(spec: FeatureSpec): Int = 2 * contextDimension(spec) + 2

    /** `s = [onehot(app_type)..., focused_task]`. Unknown app types encode as all zeros. */
    fun encodeContext(spec: FeatureSpec, appType: String, focusedTask: Boolean): DoubleArray {
        val s = DoubleArray(contextDimension(spec))
        val column = spec.appTypes.indexOf(appType)
        if (column >= 0) s[column] = 1.0
        s[s.size - 1] = if (focusedTask) 1.0 else 0.0
        return s
    }

    /** `x(s, A) = [1, s, A, A·s]`. */
    fun features(s: DoubleArray, arm: Int): DoubleArray {
        val x = DoubleArray(2 * s.size + 2)
        x[0] = 1.0
        s.copyInto(x, destinationOffset = 1)
        x[s.size + 1] = arm.toDouble()
        for (j in s.indices) x[s.size + 2 + j] = arm * s[j]
        return x
    }

    /** `a = x(s, 1) − x(s, 0) = [0, 0…0, 1, s]`: picks out the advantage of notifying. */
    fun advantage(s: DoubleArray): DoubleArray = DoubleArray(2 * s.size + 2).also { a ->
        a[s.size + 1] = 1.0
        s.copyInto(a, destinationOffset = s.size + 2)
    }

    /** The scalar reward `R` in `[0, 1]`. */
    fun reward(weights: RewardWeights, screenLocked: Boolean, appClosed: Boolean, timeToCloseSec: Int): Double =
        weights.screenLocked * (if (screenLocked) 1.0 else 0.0) +
            weights.appClosed * (if (appClosed) 1.0 else 0.0) +
            weights.timeToClose * (1.0 - timeToCloseSec.coerceIn(0, 300) / 300.0)

    /**
     * Thompson sampling probability of notifying, from the α-blend of the global and participant
     * posteriors. With no participant posterior, the global one is used alone (α = 1).
     */
    fun notifyProbability(policy: Policy, global: Posterior, participant: Posterior?, s: DoubleArray): Double {
        val a = advantage(s)
        val (m, v) = if (participant == null) {
            global.meanDot(a) to global.variance(a)
        } else {
            val alpha = policy.alpha
            val beta = 1.0 - alpha
            (alpha * global.meanDot(a) + beta * participant.meanDot(a)) to
                (alpha * alpha * global.variance(a) + beta * beta * participant.variance(a))
        }
        val pi = when {
            v > 0.0 -> standardNormalCdf(m / sqrt(v))
            m > 0.0 -> 1.0
            m < 0.0 -> 0.0
            else -> 0.5
        }
        return pi.coerceIn(policy.minProbability, policy.maxProbability)
    }

    /** Φ, the standard normal CDF. Accurate to about 1e-7. */
    fun standardNormalCdf(z: Double): Double = 0.5 * (1.0 + erf(z / sqrt(2.0)))

    /** Abramowitz & Stegun 7.1.26. */
    private fun erf(x: Double): Double {
        val t = 1.0 / (1.0 + 0.3275911 * abs(x))
        val poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))))
        val y = 1.0 - poly * exp(-x * x)
        return if (x >= 0) y else -y
    }
}

/**
 * A Gaussian posterior held as natural parameters (Λ, η), mutable so rewards can be applied in
 * place. Construction checks that Λ is a symmetric positive-definite `p × p` matrix.
 */
class Posterior(precision: Array<DoubleArray>, eta: DoubleArray) {
    private val lambda: Array<DoubleArray> = Array(precision.size) { precision[it].copyOf() }
    private val eta: DoubleArray = eta.copyOf()
    private var cholesky: Array<DoubleArray>? = null

    val dimension: Int get() = eta.size

    init {
        val p = this.eta.size
        if (p == 0) throw InvalidBanditsException("empty posterior")
        if (lambda.size != p || lambda.any { it.size != p }) {
            throw InvalidBanditsException("precision must be $p x $p")
        }
        for (i in 0 until p) for (j in 0 until i) {
            if (abs(lambda[i][j] - lambda[j][i]) > 1e-9 * (1.0 + abs(lambda[i][j]))) {
                throw InvalidBanditsException("precision is not symmetric")
            }
        }
        factor()
    }

    /** `Λ ← Λ + x xᵀ / σ²`, `η ← η + x r / σ²`. */
    fun applyReward(x: DoubleArray, reward: Double, noiseVariance: Double) {
        require(x.size == dimension)
        for (i in x.indices) {
            eta[i] += x[i] * reward / noiseVariance
            for (j in x.indices) lambda[i][j] += x[i] * x[j] / noiseVariance
        }
        cholesky = null
    }

    /** `aᵀμ = aᵀΛ⁻¹η`. */
    fun meanDot(a: DoubleArray): Double {
        val z = forwardSolve(a)
        val w = forwardSolve(eta)
        return z.indices.sumOf { z[it] * w[it] }
    }

    /** `aᵀΣa = aᵀΛ⁻¹a`. */
    fun variance(a: DoubleArray): Double = forwardSolve(a).sumOf { it * it }

    fun precisionRows(): List<List<Double>> = lambda.map { it.toList() }
    fun etaList(): List<Double> = eta.toList()

    /** Solves `L z = b` where `Λ = L Lᵀ`. */
    private fun forwardSolve(b: DoubleArray): DoubleArray {
        require(b.size == dimension)
        val l = cholesky ?: factor()
        val z = DoubleArray(b.size)
        for (i in b.indices) {
            var sum = b[i]
            for (k in 0 until i) sum -= l[i][k] * z[k]
            z[i] = sum / l[i][i]
        }
        return z
    }

    private fun factor(): Array<DoubleArray> {
        val p = dimension
        val l = Array(p) { DoubleArray(p) }
        for (i in 0 until p) {
            for (j in 0..i) {
                var sum = lambda[i][j]
                for (k in 0 until j) sum -= l[i][k] * l[j][k]
                if (i == j) {
                    if (!(sum > 0.0) || sum.isInfinite()) throw InvalidBanditsException("precision is not positive-definite")
                    l[i][i] = sqrt(sum)
                } else {
                    l[i][j] = sum / l[j][j]
                }
            }
        }
        cholesky = l
        return l
    }

    companion object {
        fun of(bandit: Bandit): Posterior = Posterior(
            bandit.precision.map { row -> row.toDoubleArray() }.toTypedArray(),
            bandit.eta.toDoubleArray()
        )
    }
}

/** Checks a response from `/bandit/sync` before the phone stores it. */
fun Bandits.validate() {
    try {
        val policy = policy
        val p = BanditMath.parameterDimension(policy.features)
        if (policy.alpha !in 0.0..1.0) throw InvalidBanditsException("alpha must be in [0, 1]")
        if (policy.minProbability !in 0.0..0.5) throw InvalidBanditsException("min_probability must be in [0, 0.5]")
        if (policy.maxProbability !in 0.5..1.0) throw InvalidBanditsException("max_probability must be in [0.5, 1]")
        if (!(policy.noiseVariance > 0.0)) throw InvalidBanditsException("noise_variance must be > 0")
        val w = policy.reward
        if (w.screenLocked < 0 || w.appClosed < 0 || w.timeToClose < 0 ||
            abs(w.screenLocked + w.appClosed + w.timeToClose - 1.0) > 1e-3
        ) {
            throw InvalidBanditsException("reward weights must be non-negative and sum to 1")
        }
        for ((name, bandit) in listOf("global" to global, "participant" to participant)) {
            if (bandit == null) {
                if (name == "global") throw InvalidBanditsException("global bandit is missing")
                continue
            }
            if (bandit.eta.size != p) throw InvalidBanditsException("$name bandit has p=${bandit.eta.size}, expected $p")
            Posterior.of(bandit)
        }
    } catch (e: InvalidBanditsException) {
        throw e
    } catch (e: RuntimeException) {
        // Missing fields arrive as nulls from Gson and surface here.
        throw InvalidBanditsException("malformed bandits: ${e.message}")
    }
}
