package com.tealamore.kthd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContinuousUsageTrackerTest {
    private val own = "com.tealamore.kthd"
    private val insta = "com.instagram.android"
    private val chat = "com.whatsapp"
    private val sec = 1000L
    private val min = 60 * sec

    private fun tracker() = ContinuousUsageTracker(own)

    @Test
    fun triggersAfterFiveMinutesOnce() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertNull(t.checkTrigger(5 * min - sec))
        assertEquals(insta, t.checkTrigger(5 * min))
        assertNull(t.checkTrigger(6 * min))
    }

    @Test
    fun screensInsideOneAppDontReset() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)          // one activity pauses...
        t.onResumed(insta, 2 * min + 50)    // ...and the next one resumes
        assertEquals(5L * 60, t.continuousSeconds(5 * min))
        assertEquals(insta, t.checkTrigger(5 * min))
        assertEquals(1, t.switchCount)
    }

    @Test
    fun briefVisitToAnotherAppDoesntReset() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(chat, 2 * min)
        t.onPaused(chat, 2 * min + 8 * sec)
        t.onResumed(insta, 2 * min + 9 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
        assertEquals(3, t.switchCount)
    }

    @Test
    fun gapLongerThanTenSecondsStartsOver() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 2 * min)
        t.onResumed(chat, 2 * min)
        t.onResumed(insta, 2 * min + 11 * sec)
        assertNull(t.checkTrigger(5 * min))
        assertEquals(insta, t.checkTrigger(7 * min + 11 * sec))
    }

    @Test
    fun shortLockDoesntResetLongLockDoes() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.interrupted(1 * min)
        t.onResumed(insta, 1 * min + 5 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))

        val u = tracker()
        u.onResumed(insta, 0)
        u.interrupted(1 * min)
        u.onResumed(insta, 2 * min)
        assertNull(u.checkTrigger(5 * min))
    }

    @Test
    fun neverTriggersWhileAway() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 4 * min + 59 * sec)
        assertNull(t.checkTrigger(5 * min))
        assertNull(t.continuousSeconds(5 * min))
    }

    @Test
    fun neverTriggersForKthdItself() {
        val t = tracker()
        t.onResumed(own, 0)
        assertNull(t.checkTrigger(10 * min))
    }

    @Test
    fun otherAppForMoreThanTenSecondsBecomesItsOwnRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onResumed(chat, 1 * min)
        assertEquals(chat, t.activePackage)
        assertEquals(chat, t.checkTrigger(6 * min))
    }
}
