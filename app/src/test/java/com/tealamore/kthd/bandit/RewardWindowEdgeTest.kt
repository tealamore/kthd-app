package com.tealamore.kthd.bandit

import com.tealamore.kthd.RewardEvaluator
import com.tealamore.kthd.bandit.RewardGapFiller.ACTIVITY_RESUMED
import com.tealamore.kthd.bandit.RewardGapFiller.DEVICE_STARTUP
import com.tealamore.kthd.bandit.RewardGapFiller.KEYGUARD_SHOWN
import com.tealamore.kthd.bandit.RewardGapFiller.SCREEN_NON_INTERACTIVE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tries to break the reward window: closes right at 0 and 300 seconds, clocks going backwards,
 * events at the very edges of a gap, events out of order, and progress that must never be undone.
 */
class RewardWindowEdgeTest {

    private val start = 1_000_000L
    private val kthd = "com.tealamore.kthd"

    // --- the live evaluator ---

    private fun evaluate(
        foreground: String?,
        nowMs: Long,
        screenOff: Boolean = false,
        locked: Boolean = false,
        before: RewardEvaluator.RewardState = RewardEvaluator.RewardState(false, false, 300)
    ) = RewardEvaluator.evaluate(
        targetPackage = TARGET_PACKAGE,
        currentForegroundPackage = foreground,
        isScreenOff = screenOff,
        isLocked = locked,
        startTimeMs = start,
        nowMs = nowMs,
        previousScreenLockedEver = before.screenLocked,
        previousAppClosedEver = before.appClosed,
        previousTimeToCloseSec = before.timeToCloseSec
    )

    @Test
    fun closingInTheFirstSecondScoresZeroSeconds() {
        assertEquals(RewardEvaluator.RewardState(false, true, 0), evaluate(kthd, start + 999))
    }

    @Test
    fun partSecondsAreRoundedDown() {
        assertEquals(45, evaluate(kthd, start + 45_999).timeToCloseSec)
    }

    @Test
    fun aCloseSeenAfterTheWindowIsCappedAtThreeHundredSeconds() {
        assertEquals(300, evaluate(kthd, start + 301_000).timeToCloseSec)
        assertEquals(300, evaluate(kthd, start + 10L * 24 * 3600 * 1000).timeToCloseSec)
    }

    @Test
    fun aClockSetBackBeforeTheWindowGivesZeroNotANegativeTime() {
        assertEquals(0, evaluate(kthd, start - 60_000).timeToCloseSec)
    }

    @Test
    fun lockingClosesTheAppBecauseTheServiceClearsTheForegroundApp() {
        // While locked the service sets the foreground app to null, so lock counts as closing.
        val state = evaluate(null, start + 30_000, screenOff = true, locked = true)
        assertEquals(RewardEvaluator.RewardState(true, true, 30), state)
    }

    @Test
    fun screenOffWithoutLockLocksButDoesNotClose() {
        val state = evaluate(TARGET_PACKAGE, start + 30_000, screenOff = true)
        assertEquals(RewardEvaluator.RewardState(true, false, 300), state)
    }

    @Test
    fun reopeningTheAppNeverUndoesAClose() {
        val closed = evaluate(kthd, start + 20_000)
        val reopened = evaluate(TARGET_PACKAGE, start + 40_000, before = closed)
        assertEquals(RewardEvaluator.RewardState(false, true, 20), reopened)
    }

    @Test
    fun aSecondCloseDoesNotMoveTheTimeToClose() {
        val first = evaluate(kthd, start + 20_000)
        assertEquals(20, evaluate("com.other", start + 200_000, before = first).timeToCloseSec)
    }

    @Test
    fun unlockingNeverUndoesALock() {
        val locked = evaluate(null, start + 10_000, screenOff = true, locked = true)
        val unlocked = evaluate(TARGET_PACKAGE, start + 20_000, before = locked)
        assertTrue(unlocked.screenLocked)
    }

    @Test
    fun theTargetInFrontTheWholeTimeEndsNeverClosed() {
        var state = RewardEvaluator.RewardState(false, false, 300)
        for (s in 0..300) state = evaluate(TARGET_PACKAGE, start + s * 1000L, before = state)
        assertEquals(RewardEvaluator.RewardState(false, false, 300), state)
    }

    @Test
    fun aDifferentPackageNameCaseIsADifferentApp() {
        assertTrue(evaluate(TARGET_PACKAGE.uppercase(), start + 5_000).appClosed)
    }

    // --- filling a gap from usage history ---

    private val nothingYet = WindowProgress(screenLocked = false, appClosed = false, timeToCloseSec = 300)

    private fun fill(
        events: List<UsageEventRecord>,
        progress: WindowProgress = nothingYet,
        gapStart: Long = start,
        gapEnd: Long = start + 300_000,
        bootTime: Long = 0L
    ) = RewardGapFiller.fill(progress, events, TARGET_PACKAGE, start, gapStart, gapEnd, bootTime)

    @Test
    fun eventsExactlyAtTheGapEdgesCount() {
        assertEquals(
            WindowProgress(true, true, 0),
            fill(listOf(UsageEventRecord(start, KEYGUARD_SHOWN, null)))
        )
        assertEquals(
            WindowProgress(true, true, 300),
            fill(listOf(UsageEventRecord(start + 300_000, KEYGUARD_SHOWN, null)))
        )
    }

    @Test
    fun eventsOneMillisecondOutsideTheGapAreIgnored() {
        val events = listOf(
            UsageEventRecord(start + 9_999, KEYGUARD_SHOWN, null),
            UsageEventRecord(start + 60_001, KEYGUARD_SHOWN, null)
        )
        assertEquals(nothingYet, fill(events, gapStart = start + 10_000, gapEnd = start + 60_000))
    }

    @Test
    fun aBootExactlyAtTheGapStartIsTheLastWatchedMomentNotARestart() {
        assertEquals(nothingYet, fill(emptyList(), gapStart = start + 10_000, bootTime = start + 10_000))
        assertEquals(
            WindowProgress(true, true, 10),
            fill(emptyList(), gapStart = start + 10_000, bootTime = start + 10_001)
        )
    }

    @Test
    fun aBootAfterTheGapIsIgnored() {
        assertEquals(nothingYet, fill(emptyList(), gapEnd = start + 60_000, bootTime = start + 60_001))
    }

    @Test
    fun eventsOutOfOrderStillGiveTheEarliestClose() {
        val events = listOf(
            UsageEventRecord(start + 200_000, ACTIVITY_RESUMED, "com.other"),
            UsageEventRecord(start + 50_000, ACTIVITY_RESUMED, "com.another"),
            UsageEventRecord(start + 120_000, KEYGUARD_SHOWN, null)
        )
        assertEquals(WindowProgress(true, true, 50), fill(events))
    }

    @Test
    fun anEventBeforeTheWindowStartCountsAsZeroSeconds() {
        val result = fill(listOf(UsageEventRecord(start - 5_000, ACTIVITY_RESUMED, "com.other")), gapStart = start - 10_000)
        assertEquals(WindowProgress(false, true, 0), result)
    }

    @Test
    fun aResumeWithNoPackageNameIsNotAClose() {
        assertEquals(nothingYet, fill(listOf(UsageEventRecord(start + 5_000, ACTIVITY_RESUMED, null))))
    }

    @Test
    fun openingKthdFromTheCheckInClosesTheTargetApp() {
        assertEquals(
            WindowProgress(false, true, 12),
            fill(listOf(UsageEventRecord(start + 12_000, ACTIVITY_RESUMED, kthd)))
        )
    }

    @Test
    fun unknownEventTypesAreIgnored() {
        val events = (0..40).filter { it !in setOf(ACTIVITY_RESUMED, SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, 26, DEVICE_STARTUP) }
            .map { UsageEventRecord(start + 1_000L * it, it, "com.other") }
        assertEquals(nothingYet, fill(events))
    }

    @Test
    fun aStartupEventLocksAndCloses() {
        assertEquals(
            WindowProgress(true, true, 90),
            fill(listOf(UsageEventRecord(start + 90_000, DEVICE_STARTUP, null)))
        )
    }

    @Test
    fun aBootAfterAnEarlierCloseKeepsTheEarlierClose() {
        val events = listOf(UsageEventRecord(start + 20_000, ACTIVITY_RESUMED, "com.other"))
        assertEquals(WindowProgress(true, true, 20), fill(events, bootTime = start + 100_000))
    }

    @Test
    fun progressAlreadyLockedStaysLocked() {
        val earlier = WindowProgress(screenLocked = true, appClosed = false, timeToCloseSec = 300)
        val result = fill(listOf(UsageEventRecord(start + 50_000, ACTIVITY_RESUMED, TARGET_PACKAGE)), progress = earlier)
        assertTrue(result.screenLocked)
        assertFalse(result.appClosed)
    }

    @Test
    fun anEmptyGapChangesNothing() {
        val earlier = WindowProgress(screenLocked = true, appClosed = true, timeToCloseSec = 33)
        assertEquals(earlier, fill(emptyList(), progress = earlier, gapStart = start + 50_000, gapEnd = start + 50_000))
    }
}
