package com.tealamore.kthd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The trigger fires again in a long run: 5 minutes after the previous decision's 5-minute
 * reward window closes, so at about 5, 15, 25 minutes of one app (study design decision,
 * December 13, 2026). A run that ends starts the count again.
 */
class ContinuousUsageTrackerRetriggerTest {
    private val own = "com.tealamore.kthd"
    private val insta = "com.instagram.android"
    private val chat = "com.whatsapp"
    private val sec = 1000L
    private val min = 60 * sec

    private fun tracker() = ContinuousUsageTracker(own)

    @Test
    fun stillInTheRunWhenTheWindowClosesTriggersFiveMinutesLater() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        assertNull(t.checkTrigger(10 * min))           // the window has just closed
        assertNull(t.checkTrigger(15 * min - 1))
        assertEquals(insta, t.checkTrigger(15 * min))
        assertEquals(15L * 60, t.continuousSeconds(15 * min))
        assertNull(t.checkTrigger(15 * min + sec))     // returned once
        assertEquals(insta, t.checkTrigger(25 * min))
    }

    @Test
    fun theNextDecisionCountsFromWhenTheLastOneWasActuallyMade() {
        // A poll that runs late moves the whole schedule with it, so windows never overlap.
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min + 7 * sec))
        assertNull(t.checkTrigger(15 * min + 6 * sec))
        assertEquals(insta, t.checkTrigger(15 * min + 7 * sec))
    }

    @Test
    fun aRunThatEndsMidWindowStartsCountingAgain() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onPaused(insta, 7 * min)                     // gone for 11 s, during the window
        t.onResumed(insta, 7 * min + 11 * sec)
        assertNull(t.checkTrigger(12 * min + 11 * sec - 1))
        assertEquals(insta, t.checkTrigger(12 * min + 11 * sec)) // 5 minutes of the new run
    }

    @Test
    fun aRunThatEndsAfterTheWindowStartsCountingAgain() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onResumed(chat, 12 * min)                    // a real switch, after the window
        assertNull(t.checkTrigger(15 * min))           // Instagram's decision time doesn't carry over
        assertEquals(chat, t.checkTrigger(17 * min))
    }

    @Test
    fun aShortBreakAroundTheDecisionTimeWaitsAndThenTriggers() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onPaused(insta, 15 * min - 5 * sec)          // away across the 15-minute mark...
        assertNull(t.checkTrigger(15 * min))
        t.onResumed(insta, 15 * min + 5 * sec)         // ...back within 10 s: same run
        assertEquals(insta, t.checkTrigger(15 * min + 5 * sec))
    }

    @Test
    fun aShortLockAroundTheDecisionTimeWaitsAndThenTriggers() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.interrupted(15 * min - 3 * sec)
        assertNull(t.checkTrigger(15 * min))
        t.onResumed(insta, 15 * min + 6 * sec)
        assertEquals(insta, t.checkTrigger(15 * min + 6 * sec))
    }

    @Test
    fun aLongBreakAroundTheDecisionTimeStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onPaused(insta, 15 * min - 5 * sec)
        t.onResumed(insta, 15 * min + 6 * sec)         // 11 s away: a new run
        assertNull(t.checkTrigger(15 * min + 6 * sec))
        assertEquals(insta, t.checkTrigger(20 * min + 6 * sec))
    }

    @Test
    fun aRestartedServiceStartsANewCount() {
        // The run is only in memory: after Android restarts the service, a fresh tracker
        // counts from the first event it sees.
        val before = tracker()
        before.onResumed(insta, 0)
        assertEquals(insta, before.checkTrigger(5 * min))
        val after = tracker()
        after.onResumed(insta, 8 * min)
        assertNull(after.checkTrigger(12 * min))
        assertEquals(insta, after.checkTrigger(13 * min))
    }

    @Test
    fun kthdItselfStillNeverTriggers() {
        val t = tracker()
        t.onResumed(own, 0)
        for (m in 1..60) assertNull(t.checkTrigger(m * min))
    }

    @Test
    fun theWindowAndThresholdCanBeConfigured() {
        val t = ContinuousUsageTracker(own, thresholdMs = 2 * sec, rewardWindowMs = 3 * sec)
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(2 * sec))
        assertNull(t.checkTrigger(7 * sec - 1))
        assertEquals(insta, t.checkTrigger(7 * sec))
    }
}
