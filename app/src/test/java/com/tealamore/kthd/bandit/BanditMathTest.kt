package com.tealamore.kthd.bandit

import com.google.gson.Gson
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BanditMathTest {

    private val spec = ContractExample.policy.features
    private val s = BanditMath.encodeContext(spec, "SOCIAL", focusedTask = true)

    // --- encoding ------------------------------------------------------------------------

    @Test
    fun contextIsOneHotAppTypeThenFocusedTask() {
        assertArrayEquals(doubleArrayOf(1.0, 0.0, 1.0), s, 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, 0.0), BanditMath.encodeContext(spec, "GAME", false), 0.0)
    }

    @Test
    fun unknownAppTypeEncodesAsTheReferenceCategory() {
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 1.0), BanditMath.encodeContext(spec, "NEWS", true), 0.0)
    }

    @Test
    fun featureAndAdvantageVectorsFollowTheContractOrder() {
        assertEquals(ContractExample.P, BanditMath.parameterDimension(spec))
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 0.0, 1.0, 1.0, 1.0, 0.0, 1.0), BanditMath.features(s, 1), 0.0)
        assertArrayEquals(doubleArrayOf(1.0, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0), BanditMath.features(s, 0), 0.0)
        assertArrayEquals(doubleArrayOf(0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 1.0), BanditMath.advantage(s), 0.0)
    }

    // --- reward --------------------------------------------------------------------------

    @Test
    fun rewardIsNormalizedBetweenZeroAndOne() {
        val w = ContractExample.policy.reward
        assertEquals(0.95, BanditMath.reward(w, screenLocked = true, appClosed = true, timeToCloseSec = 45), 1e-12)
        assertEquals(1.0, BanditMath.reward(w, screenLocked = true, appClosed = true, timeToCloseSec = 0), 1e-12)
        assertEquals(0.0, BanditMath.reward(w, screenLocked = false, appClosed = false, timeToCloseSec = 300), 1e-12)
    }

    // --- decision ------------------------------------------------------------------------

    @Test
    fun notifyProbabilityMatchesTheContractExample() {
        val pi = BanditMath.notifyProbability(
            ContractExample.policy,
            Posterior.of(ContractExample.global),
            Posterior.of(ContractExample.participant),
            s
        )
        assertEquals(ContractExample.PROBABILITY, pi, 1e-6)
    }

    @Test
    fun withoutAParticipantBanditTheGlobalOneIsUsedAlone() {
        val pi = BanditMath.notifyProbability(ContractExample.policy, Posterior.of(ContractExample.global), null, s)
        assertEquals(ContractExample.GLOBAL_ONLY_PROBABILITY, pi, 1e-6)
    }

    @Test
    fun probabilityIsClampedToThePolicyBounds() {
        val confident = ContractExample.global.copy(eta = List(ContractExample.P) { if (it >= 4) 200.0 else 0.0 })
        val pessimistic = ContractExample.global.copy(eta = List(ContractExample.P) { if (it >= 4) -200.0 else 0.0 })
        assertEquals(0.9, BanditMath.notifyProbability(ContractExample.policy, Posterior.of(confident), null, s), 0.0)
        assertEquals(0.1, BanditMath.notifyProbability(ContractExample.policy, Posterior.of(pessimistic), null, s), 0.0)
    }

    @Test
    fun standardNormalCdf() {
        assertEquals(0.5, BanditMath.standardNormalCdf(0.0), 1e-9)
        assertEquals(0.9750021, BanditMath.standardNormalCdf(1.96), 1e-6)
        assertEquals(0.0249979, BanditMath.standardNormalCdf(-1.96), 1e-6)
    }

    // --- update --------------------------------------------------------------------------

    @Test
    fun updateMatchesTheContractExample() {
        val posterior = Posterior.of(ContractExample.global)
        posterior.applyReward(BanditMath.features(s, 1), 0.95, noiseVariance = 1.0)

        val expectedEta = listOf(1.15, 0.95, 0.0, 0.95, 1.35, 1.15, -0.2, 1.35)
        assertArrayEquals(expectedEta.toDoubleArray(), posterior.etaList().toDoubleArray(), 1e-12)
        val x = BanditMath.features(s, 1)
        val precision = posterior.precisionRows()
        for (i in 0 until ContractExample.P) for (j in 0 until ContractExample.P) {
            val expected = (if (i == j) 2.0 else 0.0) + x[i] * x[j]
            assertEquals(expected, precision[i][j], 0.0)
        }
    }

    @Test
    fun anUpdateMovesTheMeanTowardsTheObservedReward() {
        val posterior = Posterior.of(ContractExample.global)
        val a = BanditMath.advantage(s)
        val before = posterior.meanDot(a)
        repeat(50) { posterior.applyReward(BanditMath.features(s, 1), 1.0, 1.0) }
        assertTrue(posterior.meanDot(a) > before)
        assertTrue(posterior.variance(a) < 1.5)
    }

    // --- validation ----------------------------------------------------------------------

    @Test
    fun validBanditsPassValidation() {
        ContractExample.bandits.validate()
        ContractExample.globalOnly.validate()
    }

    @Test
    fun banditsOfTheWrongSizeAreRejected() {
        val wrongSize = ContractExample.bandits.copy(
            policy = ContractExample.policy.copy(features = FeatureSpec(listOf("SOCIAL")))
        )
        assertThrows(InvalidBanditsException::class.java) { wrongSize.validate() }
    }

    @Test
    fun aPrecisionThatIsNotPositiveDefiniteIsRejected() {
        val singular = ContractExample.global.copy(precision = ContractExample.diagonal(0.0))
        assertThrows(InvalidBanditsException::class.java) { ContractExample.bandits.copy(global = singular).validate() }
    }

    @Test
    fun rewardWeightsMustSumToOne() {
        val bad = ContractExample.policy.copy(reward = RewardWeights(0.5, 0.5, 0.5))
        assertThrows(InvalidBanditsException::class.java) { ContractExample.bandits.copy(policy = bad).validate() }
    }

    @Test
    fun aResponseWithMissingFieldsIsRejected() {
        val parsed = Gson().fromJson("""{"global":{"version":1}}""", Bandits::class.java)
        assertThrows(InvalidBanditsException::class.java) { parsed.validate() }
    }
}
