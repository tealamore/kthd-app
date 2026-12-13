package com.tealamore.kthd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Tries to break the 5-minute trigger: gaps right at the 10-second limit, events out of order,
 * KTHD itself in the middle of a run, clocks going backwards, and runs that should not trigger
 * twice.
 */
class ContinuousUsageTrackerEdgeTest {
    private val own = "com.tealamore.kthd"
    private val insta = "com.instagram.android"
    private val chat = "com.whatsapp"
    private val maps = "com.google.android.apps.maps"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val sec = 1000L
    private val min = 60 * sec

    private fun tracker() = ContinuousUsageTracker(own)

    // --- the 5-minute threshold ---

    @Test
    fun triggersAtExactlyFiveMinutesNotAMillisecondBefore() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertNull(t.checkTrigger(5 * min - 1))
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aLongRunTriggersEveryTenMinutesAfterTheFirstFive() {
        // 5 minutes, then 5 after each 5-minute reward window: 5, 15, 25, ... 115.
        val t = tracker()
        t.onResumed(insta, 0)
        val fired = (1..120).filter { t.checkTrigger(it * min) != null }
        assertEquals((5..115 step 10).toList(), fired)
        assertEquals(120L * 60, t.continuousSeconds(120 * min))
    }

    @Test
    fun aRealBreakAllowsANewTrigger() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onPaused(insta, 6 * min)
        t.onResumed(insta, 6 * min + 11 * sec)
        assertNull(t.checkTrigger(10 * min))
        assertEquals(insta, t.checkTrigger(11 * min + 11 * sec))
    }

    @Test
    fun returningWithinTheGapDoesNotTriggerTheSameRunAgain() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onPaused(insta, 6 * min)
        t.onResumed(chat, 6 * min)
        t.onResumed(insta, 6 * min + 5 * sec)
        assertNull(t.checkTrigger(15 * min - 1))      // same run: no new decision early
        assertEquals(insta, t.checkTrigger(15 * min)) // next one is still due at 15 minutes
    }

    @Test
    fun checkingEarlyDoesNotUseUpTheTrigger() {
        val t = tracker()
        t.onResumed(insta, 0)
        for (s in 0 until 300 step 20) assertNull(t.checkTrigger(s * sec))
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aShorterThresholdAndGapCanBeConfigured() {
        val t = ContinuousUsageTracker(own, thresholdMs = 2 * sec, maxGapMs = 500)
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * sec)
        t.onResumed(insta, 1 * sec + 501)
        assertNull(t.checkTrigger(2 * sec))
        assertEquals(insta, t.checkTrigger(3 * sec + 501))
    }

    // --- the 10-second gap ---

    @Test
    fun aGapOfExactlyTenSecondsInsideOneAppKeepsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.onResumed(insta, 1 * min + 10 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aGapOfTenSecondsAndOneMillisecondInsideOneAppStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.onResumed(insta, 1 * min + 10 * sec + 1)
        assertNull(t.checkTrigger(5 * min))
        assertEquals(0L, t.continuousSeconds(1 * min + 10 * sec + 1))
    }

    @Test
    fun aVisitToAnotherAppOfExactlyTenSecondsKeepsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.onResumed(chat, 1 * min)
        t.onResumed(insta, 1 * min + 10 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aVisitToAnotherAppOfTenSecondsAndOneMillisecondStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.onResumed(chat, 1 * min)
        t.onResumed(insta, 1 * min + 10 * sec + 1)
        assertNull(t.checkTrigger(5 * min))
    }

    @Test
    fun theGapIsCountedFromWhenTheAppLeftNotWhenTheNextAppArrived() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)                  // left here
        t.onResumed(chat, 1 * min + 8 * sec)        // chat only shows up 8 s later
        t.onResumed(insta, 1 * min + 11 * sec)      // 11 s after leaving: too long
        assertNull(t.checkTrigger(5 * min))
    }

    @Test
    fun timeAwayInsideTheGapStillCountsTowardsTheFiveMinutes() {
        // The design counts a short break as part of the run, so the run is 5 minutes from
        // its start, not 5 minutes of time on screen.
        val t = tracker()
        t.onResumed(insta, 0)
        repeat(20) { i ->
            val at = (i + 1) * 14 * sec
            t.onPaused(insta, at)
            t.onResumed(insta, at + 9 * sec)
        }
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aLongLockAfterAShortOneStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.interrupted(1 * min)
        t.onResumed(insta, 1 * min + 3 * sec)
        t.interrupted(2 * min)
        t.onResumed(insta, 2 * min + 30 * sec)
        assertNull(t.checkTrigger(5 * min))
        assertEquals(insta, t.checkTrigger(7 * min + 30 * sec))
    }

    @Test
    fun aLockReportedAfterThePauseKeepsThePauseTime() {
        // The service sees the screen off at its next poll, after the app's pause event.
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.interrupted(1 * min + 15 * sec)
        t.onResumed(insta, 1 * min + 18 * sec)      // 18 s after the pause
        assertNull(t.checkTrigger(5 * min))
    }

    // --- events in odd orders ---

    @Test
    fun theNextAppResumingBeforeTheLastOnePausesIsHandled() {
        // Android can log B's resume before A's pause.
        val t = tracker()
        t.onResumed(insta, 0)
        t.onResumed(chat, 1 * min)
        t.onPaused(insta, 1 * min + 1)
        assertEquals(chat, t.activePackage)
        t.onPaused(chat, 1 * min + 4 * sec)
        t.onResumed(insta, 1 * min + 5 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aPauseFromAnAppThatIsNotInFrontIsIgnored() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(chat, 1 * min)
        assertEquals(insta, t.activePackage)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aRepeatedResumeOfTheAppInFrontChangesNothing() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onResumed(insta, 1 * min)
        t.onResumed(insta, 2 * min)
        assertEquals(1, t.switchCount)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aRepeatedPauseKeepsTheFirstPauseTime() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 1 * min)
        t.onPaused(insta, 1 * min + 9 * sec)
        t.onResumed(insta, 1 * min + 11 * sec)      // 11 s after the first pause
        assertNull(t.checkTrigger(5 * min))
    }

    @Test
    fun aClockThatJumpsBackwardsDoesNotCrashOrTrigger() {
        val t = tracker()
        t.onResumed(insta, 10 * min)
        t.onPaused(insta, 11 * min)
        t.onResumed(insta, 9 * min)                 // the clock was set back
        assertNull(t.checkTrigger(9 * min))
        assertEquals(-60L, t.continuousSeconds(9 * min))
    }

    @Test
    fun nothingHappensBeforeAnyApp() {
        val t = tracker()
        t.interrupted(0)
        t.onPaused(insta, 0)
        assertNull(t.checkTrigger(10 * min))
        assertNull(t.activePackage)
        assertNull(t.continuousSeconds(10 * min))
        assertEquals(0, t.switchCount)
    }

    // --- KTHD itself ---

    @Test
    fun aQuickLookAtKthdDoesNotBreakAnotherAppsRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(own, 2 * min)
        t.onResumed(insta, 2 * min + 6 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun kthdNeverTriggersEvenAfterReturningToIt() {
        val t = tracker()
        t.onResumed(own, 0)
        t.onResumed(insta, 1 * min)
        t.onResumed(own, 1 * min + 3 * sec)
        assertNull(t.checkTrigger(30 * min))
    }

    // --- switch count ---

    @Test
    fun switchCountCountsEveryChangeOfAppIncludingReturns() {
        val t = tracker()
        t.onResumed(insta, 0)                       // 1
        t.onResumed(chat, 1 * min)                  // 2
        t.onResumed(insta, 1 * min + 2 * sec)       // 3, back within the gap
        t.onPaused(insta, 2 * min)
        t.onResumed(insta, 2 * min + 1 * sec)       // same app: not a switch
        t.onResumed(maps, 3 * min)                  // 4
        assertEquals(4, t.switchCount)
    }

    @Test
    fun switchCountKeepsGrowingAcrossRuns() {
        val t = tracker()
        repeat(50) { i -> t.onResumed(if (i % 2 == 0) insta else chat, i * min) }
        assertEquals(50, t.switchCount)
    }

    // --- a break through several apps (design decision: still one break) ---

    @Test
    fun aShortBreakThroughTwoOtherAppsKeepsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(launcher, 2 * min)
        t.onResumed(chat, 2 * min + 2 * sec)
        t.onResumed(launcher, 2 * min + 4 * sec)
        t.onResumed(insta, 2 * min + 6 * sec)       // back after 6 s in total
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aBreakOfExactlyTenSecondsThroughThreeAppsKeepsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(launcher, 2 * min)
        t.onResumed(chat, 2 * min + 3 * sec)
        t.onResumed(maps, 2 * min + 6 * sec)
        t.onResumed(insta, 2 * min + 10 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun aBreakOfTenSecondsAndOneMillisecondThroughTwoAppsStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(launcher, 2 * min)
        t.onResumed(chat, 2 * min + 5 * sec)
        t.onResumed(insta, 2 * min + 10 * sec + 1)
        assertNull(t.checkTrigger(5 * min))
        assertEquals(0L, t.continuousSeconds(2 * min + 10 * sec + 1))
    }

    @Test
    fun aMultiAppBreakDoesNotMoveTheNextDecision() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
        t.onResumed(launcher, 6 * min)
        t.onResumed(chat, 6 * min + 2 * sec)
        t.onResumed(insta, 6 * min + 4 * sec)
        assertNull(t.checkTrigger(15 * min - 1))
        assertEquals(insta, t.checkTrigger(15 * min))
    }

    @Test
    fun anAppVisitedDuringTheBreakAndKeptBecomesItsOwnRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onResumed(launcher, 2 * min)
        t.onResumed(chat, 2 * min + 2 * sec)        // stays in chat
        assertEquals(chat, t.activePackage)
        assertNull(t.checkTrigger(7 * min + 1 * sec))
        assertEquals(chat, t.checkTrigger(7 * min + 2 * sec))
        t.onResumed(insta, 8 * min)                 // far too late for the old run
        assertEquals(0L, t.continuousSeconds(8 * min))
    }

    @Test
    fun theBreakCountsFromLeavingTheAppNotFromTheLastDetour() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onResumed(chat, 2 * min)                  // insta left at 2:00
        t.onResumed(launcher, 2 * min + 9 * sec)
        t.onResumed(insta, 2 * min + 12 * sec)      // 12 s since insta left
        assertNull(t.checkTrigger(5 * min))
    }

    @Test
    fun switchCountCountsEveryAppOfAMultiAppBreak() {
        val t = tracker()
        t.onResumed(insta, 0)                       // 1
        t.onResumed(launcher, 1 * min)              // 2
        t.onResumed(chat, 1 * min + 1 * sec)        // 3
        t.onResumed(launcher, 1 * min + 2 * sec)    // 4
        t.onResumed(insta, 1 * min + 3 * sec)       // 5, the run carries on
        assertEquals(5, t.switchCount)
    }
}
