package com.tealamore.kthd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Time on the phone's home screen never triggers a decision: it isn't using an app
 * (study design decision, December 13, 2026). It still counts as leaving the app.
 */
class ContinuousUsageTrackerHomeScreenTest {
    private val own = "com.tealamore.kthd"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val insta = "com.instagram.android"
    private val sec = 1000L
    private val min = 60 * sec

    private fun tracker() = ContinuousUsageTracker(own, ignoredPackages = setOf(launcher))

    @Test
    fun anHourOnTheHomeScreenNeverTriggers() {
        val t = tracker()
        t.onResumed(launcher, 0)
        for (m in 0..60) assertNull(t.checkTrigger(m * min))
    }

    @Test
    fun otherAppsStillTrigger() {
        val t = tracker()
        t.onResumed(insta, 0)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun moreThanTenSecondsOnTheHomeScreenEndsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 4 * min)
        t.onResumed(launcher, 4 * min)
        t.onPaused(launcher, 4 * min + 11 * sec)
        t.onResumed(insta, 4 * min + 11 * sec)
        // A new Instagram run: nothing at 5 minutes from the first start.
        assertNull(t.checkTrigger(5 * min))
        assertEquals(insta, t.checkTrigger(9 * min + 11 * sec))
    }

    @Test
    fun aQuickTripThroughTheHomeScreenKeepsTheRun() {
        val t = tracker()
        t.onResumed(insta, 0)
        t.onPaused(insta, 4 * min)
        t.onResumed(launcher, 4 * min)
        t.onPaused(launcher, 4 * min + 5 * sec)
        t.onResumed(insta, 4 * min + 5 * sec)
        assertEquals(insta, t.checkTrigger(5 * min))
    }

    @Test
    fun withNoHomeScreenAppsKnownNothingChanges() {
        val t = ContinuousUsageTracker(own)
        t.onResumed(launcher, 0)
        assertEquals(launcher, t.checkTrigger(5 * min))
    }
}
