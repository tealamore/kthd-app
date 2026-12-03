package com.tealamore.kthd.bandit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalBanditsTest {

    private val s = BanditMath.encodeContext(ContractExample.policy.features, "SOCIAL", true)

    @Test
    fun withNothingPendingTheLocalBanditsAreTheSnapshot() {
        val local = LocalBandits.build(ContractExample.bandits, emptyList())
        assertEquals(ContractExample.PROBABILITY, local.notifyProbability("SOCIAL", true), 1e-6)

        val payload = local.toPayload()
        assertEquals(1L, payload.policyVersion)
        assertEquals(42L, payload.global!!.baseVersion)
        assertEquals(7L, payload.participant!!.baseVersion)
        assertEquals(ContractExample.global.eta, payload.global!!.eta)
    }

    @Test
    fun pendingRewardsAreAppliedToBothBandits() {
        val local = LocalBandits.build(ContractExample.bandits, listOf(observation(notify = true)))

        val expectedGlobal = Posterior.of(ContractExample.global).apply { applyReward(BanditMath.features(s, 1), 0.95, 1.0) }
        val expectedParticipant = Posterior.of(ContractExample.participant).apply { applyReward(BanditMath.features(s, 1), 0.95, 1.0) }
        val payload = local.toPayload()
        assertArrayEquals(expectedGlobal.etaList().toDoubleArray(), payload.global!!.eta.toDoubleArray(), 1e-12)
        assertArrayEquals(expectedParticipant.etaList().toDoubleArray(), payload.participant!!.eta.toDoubleArray(), 1e-12)
        assertEquals(expectedGlobal.precisionRows(), payload.global!!.precision)
        // The versions are still the ones the copies were downloaded as.
        assertEquals(42L, payload.global!!.baseVersion)

        val expectedPi = BanditMath.notifyProbability(ContractExample.policy, expectedGlobal, expectedParticipant, s)
        assertEquals(expectedPi, local.notifyProbability("SOCIAL", true), 1e-12)
        assertNotEquals(ContractExample.PROBABILITY, expectedPi, 1e-6)
    }

    @Test
    fun theRewardUsesTheArmThatWasPlayed() {
        val local = LocalBandits.build(ContractExample.bandits, listOf(observation(notify = false)))
        val expected = Posterior.of(ContractExample.global).apply { applyReward(BanditMath.features(s, 0), 0.95, 1.0) }
        assertArrayEquals(expected.etaList().toDoubleArray(), local.toPayload().global!!.eta.toDoubleArray(), 1e-12)
    }

    @Test
    fun observationsWithoutARewardChangeNothing() {
        val local = LocalBandits.build(
            ContractExample.bandits,
            listOf(observation(screenLocked = null, appClosed = null, timeToClose = null))
        )
        assertEquals(ContractExample.global.eta, local.toPayload().global!!.eta)
    }

    @Test
    fun withoutAParticipantBanditOnlyTheGlobalOneIsUpdated() {
        val local = LocalBandits.build(ContractExample.globalOnly, listOf(observation()))
        val payload = local.toPayload()
        assertNull(payload.participant)
        val expected = Posterior.of(ContractExample.global).apply { applyReward(BanditMath.features(s, 1), 0.95, 1.0) }
        assertArrayEquals(expected.etaList().toDoubleArray(), payload.global!!.eta.toDoubleArray(), 1e-12)
    }
}
