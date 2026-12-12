package com.tealamore.kthd.bandit

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tries to break the phone's bandit math: it must agree with the backend on real settings, stay
 * sane at the extremes, and refuse bandits it can't trust.
 */
class BanditMathEdgeTest {

    /** The settings in the backend's app/policy.py (policy version 1). */
    private val studyPolicy = Policy(
        policyVersion = 1,
        alpha = 0.5,
        minProbability = 0.1,
        maxProbability = 0.9,
        noiseVariance = 0.25,
        features = FeatureSpec(
            listOf("GAME", "AUDIO", "VIDEO", "IMAGE", "SOCIAL", "NEWS", "MAPS", "PRODUCTIVITY", "ACCESSIBILITY")
        ),
        reward = RewardWeights(1.0 / 3, 1.0 / 3, 1.0 / 3)
    )
    private val p = BanditMath.parameterDimension(studyPolicy.features)

    private fun prior(size: Int = p) = Posterior(
        Array(size) { i -> DoubleArray(size) { j -> if (i == j) 1.0 else 0.0 } },
        DoubleArray(size)
    )

    private fun context(appType: String, focused: Boolean) =
        BanditMath.encodeContext(studyPolicy.features, appType, focused)

    // --- agreement with the backend ----------------------------------------------------------

    /**
     * The same six rewards applied by the backend's app/bandit.py (the participant bandit saw
     * every other one). Expected values were computed there; the two must agree, or the phone's
     * offline decisions follow a different policy from the backend's.
     */
    @Test
    fun matchesTheBackendAfterSeveralRewards() {
        val global = prior()
        val participant = prior()
        data class Step(val appType: String, val focused: Boolean, val arm: Int, val locked: Boolean, val closed: Boolean, val ttc: Int)
        val steps = listOf(
            Step("GAME", true, 1, true, true, 45),
            Step("SOCIAL", false, 0, false, false, 300),
            Step("VIDEO", true, 1, true, false, 300),
            Step("UNDEFINED", false, 1, false, true, 12),
            Step("GAME", true, 0, true, true, 0),
            Step("NEWS", false, 1, false, true, 299)
        )
        steps.forEachIndexed { i, step ->
            val x = BanditMath.features(context(step.appType, step.focused), step.arm)
            val r = BanditMath.reward(studyPolicy.reward, step.locked, step.closed, step.ttc)
            global.applyReward(x, r, studyPolicy.noiseVariance)
            if (i % 2 == 0) participant.applyReward(x, r, studyPolicy.noiseVariance)
        }

        val expected = listOf(
            Triple(context("GAME", true), 0.5264249237008745, 0.530253787216435),
            Triple(context("GAME", false), 0.573838549165965, 0.5930622642160517),
            Triple(context("SOCIAL", false), 0.5437037671964352, 0.5730589942566999),
            Triple(context("VIDEO", true), 0.44709444172536533, 0.47576710728333654),
            Triple(context("UNDEFINED", false), 0.5748106115478632, 0.6411106085652011),
            Triple(context("MAPS", true), 0.5046051273650451, 0.5210429227788632)
        )
        for ((s, blended, globalOnly) in expected) {
            assertEquals(blended, BanditMath.notifyProbability(studyPolicy, global, participant, s), 1e-6)
            assertEquals(globalOnly, BanditMath.notifyProbability(studyPolicy, global, null, s), 1e-6)
        }
        assertArrayEquals(
            doubleArrayOf(13.084444444444443, 7.8, 0.0, 1.3333333333333333),
            global.etaList().take(4).toDoubleArray(),
            1e-9
        )
    }

    @Test
    fun aFreshBanditGivesOneHalfForEveryContext() {
        for (appType in studyPolicy.features.appTypes + "UNDEFINED") {
            for (focused in listOf(true, false)) {
                assertEquals(0.5, BanditMath.notifyProbability(studyPolicy, prior(), null, context(appType, focused)), 1e-7)
            }
        }
    }

    // --- extremes ----------------------------------------------------------------------------

    @Test
    fun theNormalCdfIsBoundedAndSymmetricFarIntoTheTails() {
        for (z in listOf(-1e6, -40.0, -8.0, 8.0, 40.0, 1e6, Double.MAX_VALUE, -Double.MAX_VALUE)) {
            val phi = BanditMath.standardNormalCdf(z)
            assertTrue("Φ($z) = $phi", phi in 0.0..1.0)
        }
        assertEquals(1.0, BanditMath.standardNormalCdf(40.0), 1e-12)
        assertEquals(0.0, BanditMath.standardNormalCdf(-40.0), 1e-12)
        var z = -6.0
        while (z <= 6.0) {
            assertEquals(1.0, BanditMath.standardNormalCdf(z) + BanditMath.standardNormalCdf(-z), 1e-7)
            z += 0.25
        }
    }

    @Test
    fun theNormalCdfNeverDecreases() {
        var previous = 0.0
        var z = -10.0
        while (z <= 10.0) {
            val phi = BanditMath.standardNormalCdf(z)
            assertTrue("Φ decreased at $z", phi >= previous - 1e-12)
            previous = phi
            z += 0.01
        }
    }

    @Test
    fun thousandsOfIdenticalRewardsStayFiniteAndInsideTheClamp() {
        val posterior = prior()
        val s = context("SOCIAL", true)
        repeat(5000) {
            posterior.applyReward(BanditMath.features(s, 1), 1.0, 1e-6)
            posterior.applyReward(BanditMath.features(s, 0), 0.0, 1e-6)
        }
        val pi = BanditMath.notifyProbability(studyPolicy, posterior, null, s)
        assertEquals(studyPolicy.maxProbability, pi, 0.0)
        assertTrue(posterior.etaList().all { it.isFinite() })
        assertTrue(posterior.precisionRows().flatten().all { it.isFinite() })
        assertTrue(posterior.variance(BanditMath.advantage(s)) > 0.0)
    }

    @Test
    fun alphaOneIgnoresTheParticipantAndAlphaZeroIgnoresTheGlobalBandit() {
        val s = context("GAME", false)
        val good = prior().apply {
            repeat(100) {
                applyReward(BanditMath.features(s, 1), 1.0, 0.25)
                applyReward(BanditMath.features(s, 0), 0.0, 0.25)
            }
        }
        val bad = prior().apply {
            repeat(100) {
                applyReward(BanditMath.features(s, 1), 0.0, 0.25)
                applyReward(BanditMath.features(s, 0), 1.0, 0.25)
            }
        }
        val open = studyPolicy.copy(minProbability = 0.0, maxProbability = 1.0)
        assertEquals(
            BanditMath.notifyProbability(open, good, null, s),
            BanditMath.notifyProbability(open.copy(alpha = 1.0), good, bad, s),
            1e-12
        )
        assertEquals(
            BanditMath.notifyProbability(open, good, null, s),
            BanditMath.notifyProbability(open.copy(alpha = 0.0), bad, good, s),
            1e-12
        )
        assertTrue(BanditMath.notifyProbability(open, good, null, s) > 0.999)
        assertTrue(BanditMath.notifyProbability(open, bad, null, s) < 0.001)
    }

    @Test
    fun aClampOfOneValueAlwaysGivesThatValue() {
        val fixed = studyPolicy.copy(minProbability = 0.5, maxProbability = 0.5)
        val s = context("NEWS", true)
        val trained = prior().apply { repeat(50) { applyReward(BanditMath.features(s, 1), 1.0, 0.25) } }
        assertEquals(0.5, BanditMath.notifyProbability(fixed, trained, null, s), 0.0)
    }

    @Test
    fun rewardIsAlwaysBetweenZeroAndOne() {
        for (locked in listOf(true, false)) for (closed in listOf(true, false)) {
            for (ttc in listOf(Int.MIN_VALUE, -1, 0, 1, 150, 299, 300, 301, Int.MAX_VALUE)) {
                val r = BanditMath.reward(studyPolicy.reward, locked, closed, ttc)
                assertTrue("R($locked, $closed, $ttc) = $r", r in -1e-12..(1.0 + 1e-12))
            }
        }
        assertEquals(1.0 / 3, BanditMath.reward(studyPolicy.reward, false, false, -500), 1e-12)
        assertEquals(0.0, BanditMath.reward(studyPolicy.reward, false, false, 10_000), 1e-12)
    }

    @Test
    fun appTypesMatchExactly() {
        for (appType in listOf("game", "Game", " GAME", "GAME ", "")) {
            assertArrayEquals(appType, DoubleArray(10), context(appType, false), 0.0)
        }
    }

    // --- posteriors it must refuse -----------------------------------------------------------

    @Test
    fun malformedPrecisionMatricesAreRefused() {
        val bad = listOf(
            arrayOf(doubleArrayOf(0.0)) to doubleArrayOf(0.0),                                  // not positive
            arrayOf(doubleArrayOf(-1.0)) to doubleArrayOf(0.0),
            arrayOf(doubleArrayOf(Double.NaN)) to doubleArrayOf(0.0),
            arrayOf(doubleArrayOf(Double.POSITIVE_INFINITY)) to doubleArrayOf(0.0),
            arrayOf(doubleArrayOf(1.0, 2.0), doubleArrayOf(2.0, 1.0)) to doubleArrayOf(0.0, 0.0), // indefinite
            arrayOf(doubleArrayOf(1.0, 0.5), doubleArrayOf(0.4, 1.0)) to doubleArrayOf(0.0, 0.0), // not symmetric
            arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0)) to doubleArrayOf(0.0, 0.0),      // ragged
            arrayOf(doubleArrayOf(1.0)) to doubleArrayOf(0.0, 0.0),                               // wrong size
            arrayOf<DoubleArray>() to doubleArrayOf()                                             // empty
        )
        for ((precision, eta) in bad) {
            assertThrows(precision.contentDeepToString(), InvalidBanditsException::class.java) {
                Posterior(precision, eta)
            }
        }
    }

    @Test
    fun roundingNoiseInSymmetryIsAccepted() {
        Posterior(arrayOf(doubleArrayOf(2.0, 0.1), doubleArrayOf(0.1 + 1e-12, 2.0)), doubleArrayOf(0.0, 0.0))
    }

    @Test
    fun aPosteriorKeepsItsOwnCopyOfTheNumbers() {
        val precision = arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0))
        val eta = doubleArrayOf(0.5, 0.5)
        val posterior = Posterior(precision, eta)
        precision[0][0] = 1e9
        eta[0] = -1e9
        assertEquals(listOf(listOf(1.0, 0.0), listOf(0.0, 1.0)), posterior.precisionRows())
        assertEquals(listOf(0.5, 0.5), posterior.etaList())
    }

    @Test
    fun aRewardOfTheWrongSizeIsRefused() {
        val posterior = prior(4)
        assertThrows(IllegalArgumentException::class.java) {
            posterior.applyReward(doubleArrayOf(1.0, 1.0), 1.0, 0.25)
        }
        assertThrows(IllegalArgumentException::class.java) { posterior.variance(DoubleArray(5)) }
        assertEquals(List(4) { 0.0 }, posterior.etaList())
    }

    @Test
    fun aRewardNarrowsTheUncertaintyForThatContext() {
        val posterior = prior()
        val a = BanditMath.advantage(context("GAME", true))
        val before = posterior.variance(a)
        posterior.applyReward(BanditMath.features(context("GAME", true), 1), 1.0, 0.25)
        assertTrue(posterior.variance(a) < before)
    }

    // --- bandits from the backend it must refuse ---------------------------------------------

    private val good = Bandits(
        studyPolicy,
        Bandit(3, List(p) { i -> List(p) { j -> if (i == j) 1.0 else 0.0 } }, List(p) { 0.0 }),
        null
    )

    @Test
    fun theStudySettingsPassValidation() {
        good.validate()
    }

    @Test
    fun eachBadSettingIsRefused() {
        val bad = listOf(
            studyPolicy.copy(alpha = 1.0001),
            studyPolicy.copy(alpha = -0.0001),
            studyPolicy.copy(alpha = Double.NaN),
            studyPolicy.copy(minProbability = -0.01),
            studyPolicy.copy(minProbability = 0.51),
            studyPolicy.copy(maxProbability = 0.49),
            studyPolicy.copy(maxProbability = 1.01),
            studyPolicy.copy(noiseVariance = 0.0),
            studyPolicy.copy(noiseVariance = -1.0),
            studyPolicy.copy(noiseVariance = Double.NaN),
            studyPolicy.copy(reward = RewardWeights(-0.1, 0.6, 0.5)),
            studyPolicy.copy(reward = RewardWeights(0.34, 0.34, 0.34)),
            studyPolicy.copy(reward = RewardWeights(0.0, 0.0, 0.0))
        )
        for (policy in bad) {
            assertThrows(policy.toString(), InvalidBanditsException::class.java) { good.copy(policy = policy).validate() }
        }
    }

    @Test
    fun theEdgesOfEachSettingAreAccepted() {
        for (policy in listOf(
            studyPolicy.copy(alpha = 0.0), studyPolicy.copy(alpha = 1.0),
            studyPolicy.copy(minProbability = 0.0, maxProbability = 1.0),
            studyPolicy.copy(minProbability = 0.5, maxProbability = 0.5),
            studyPolicy.copy(reward = RewardWeights(1.0, 0.0, 0.0))
        )) {
            good.copy(policy = policy).validate()
        }
    }

    @Test
    fun aParticipantBanditOfTheWrongSizeIsRefusedEvenIfTheGlobalOneIsFine() {
        val small = Bandit(1, listOf(listOf(1.0)), listOf(0.0))
        assertThrows(InvalidBanditsException::class.java) { good.copy(participant = small).validate() }
    }

    @Test
    fun aGlobalBanditWithTheRightEtaButWrongMatrixIsRefused() {
        val ragged = good.global.copy(precision = good.global.precision.dropLast(1))
        assertThrows(InvalidBanditsException::class.java) { good.copy(global = ragged).validate() }
    }

    @Test
    fun validationFailuresNeverEscapeAsOtherExceptions() {
        val gson = com.google.gson.Gson()
        for (json in listOf(
            """{}""",
            """{"policy":{}}""",
            """{"policy":{"features":{}},"global":{"precision":[[1]],"eta":[0]}}""",
            """{"policy":{"alpha":0.5,"min_probability":0.1,"max_probability":0.9,"noise_variance":1,"features":{"app_types":[]},"reward":{"screen_locked":1,"app_closed":0,"time_to_close":0}},"global":{"precision":[[1,0],[0,1]]}}"""
        )) {
            val parsed = gson.fromJson(json, Bandits::class.java)
            assertThrows(json, InvalidBanditsException::class.java) { parsed.validate() }
        }
    }
}
