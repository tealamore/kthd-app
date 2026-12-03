package com.tealamore.kthd.bandit

import com.tealamore.kthd.bandit.RewardGapFiller.ACTIVITY_RESUMED
import com.tealamore.kthd.bandit.RewardGapFiller.DEVICE_SHUTDOWN
import com.tealamore.kthd.bandit.RewardGapFiller.KEYGUARD_SHOWN
import com.tealamore.kthd.bandit.RewardGapFiller.SCREEN_NON_INTERACTIVE
import org.junit.Assert.assertEquals
import org.junit.Test

class RewardGapFillerTest {

    private val start = 1_000_000L
    private val nothingYet = WindowProgress(screenLocked = false, appClosed = false, timeToCloseSec = 300)
    private val noReboot = 0L

    private fun fill(
        events: List<UsageEventRecord>,
        progress: WindowProgress = nothingYet,
        gapStart: Long = start,
        gapEnd: Long = start + 300_000,
        bootTime: Long = noReboot
    ) = RewardGapFiller.fill(progress, events, TARGET_PACKAGE, start, gapStart, gapEnd, bootTime)

    @Test
    fun nothingHappeningLeavesTheAppOpen() {
        assertEquals(nothingYet, fill(emptyList()))
    }

    @Test
    fun anotherAppComingToTheForegroundClosesTheTargetApp() {
        val result = fill(listOf(UsageEventRecord(start + 42_500, ACTIVITY_RESUMED, "com.android.launcher")))
        assertEquals(WindowProgress(screenLocked = false, appClosed = true, timeToCloseSec = 42), result)
    }

    @Test
    fun theTargetAppResumingAgainIsNotAClose() {
        assertEquals(nothingYet, fill(listOf(UsageEventRecord(start + 10_000, ACTIVITY_RESUMED, TARGET_PACKAGE))))
    }

    @Test
    fun screenOffLocksWithoutClosing() {
        val result = fill(listOf(UsageEventRecord(start + 5_000, SCREEN_NON_INTERACTIVE, null)))
        assertEquals(WindowProgress(screenLocked = true, appClosed = false, timeToCloseSec = 300), result)
    }

    @Test
    fun theKeyguardOrAShutdownLocksAndCloses() {
        assertEquals(
            WindowProgress(true, true, 7),
            fill(listOf(UsageEventRecord(start + 7_000, KEYGUARD_SHOWN, null)))
        )
        assertEquals(
            WindowProgress(true, true, 60),
            fill(listOf(UsageEventRecord(start + 60_000, DEVICE_SHUTDOWN, null)))
        )
    }

    @Test
    fun aRestartIsDetectedFromTheBootTimeWhenThereAreNoEvents() {
        val result = fill(emptyList(), gapStart = start + 30_000, bootTime = start + 90_000)
        assertEquals(WindowProgress(screenLocked = true, appClosed = true, timeToCloseSec = 90), result)
    }

    @Test
    fun aBootBeforeTheGapIsIgnored() {
        assertEquals(nothingYet, fill(emptyList(), gapStart = start + 30_000, bootTime = start - 1))
    }

    @Test
    fun eventsOutsideTheGapAreIgnored() {
        val result = fill(
            listOf(UsageEventRecord(start + 10_000, KEYGUARD_SHOWN, null)),
            gapStart = start + 20_000
        )
        assertEquals(nothingYet, result)
    }

    @Test
    fun earlierProgressIsKeptAndTheEarliestCloseWins() {
        val earlier = WindowProgress(screenLocked = true, appClosed = true, timeToCloseSec = 15)
        val result = fill(listOf(UsageEventRecord(start + 100_000, ACTIVITY_RESUMED, "other")), progress = earlier, gapStart = start + 20_000)
        assertEquals(earlier, result)
    }
}
