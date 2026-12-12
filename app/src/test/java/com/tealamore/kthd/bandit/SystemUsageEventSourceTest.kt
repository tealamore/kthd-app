package com.tealamore.kthd.bandit

import android.app.usage.UsageStatsManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Reading Android's usage history for the part of a reward window nobody watched. The gap
 * filler trusts this list to be in time order and limited to the gap, so an event from before
 * the window or a missing lock event would change the reward.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemUsageEventSourceTest {

    private lateinit var context: Context
    private val t0 = 1_700_000_000_000L

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun add(pkg: String, at: Long, type: Int) {
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        shadowOf(manager).addEvent(pkg, at, type)
    }

    @Test
    fun eventsInTheGapComeBackOldestFirstWithTheirTypeAndApp() {
        add(IG, t0 + 30_000, RewardGapFiller.ACTIVITY_RESUMED)
        add("android", t0 + 10_000, RewardGapFiller.SCREEN_NON_INTERACTIVE)
        add("android", t0 + 20_000, RewardGapFiller.KEYGUARD_SHOWN)

        val events = SystemUsageEventSource(context).events(t0, t0 + 60_000)

        assertEquals(
            listOf(
                UsageEventRecord(t0 + 10_000, RewardGapFiller.SCREEN_NON_INTERACTIVE, "android"),
                UsageEventRecord(t0 + 20_000, RewardGapFiller.KEYGUARD_SHOWN, "android"),
                UsageEventRecord(t0 + 30_000, RewardGapFiller.ACTIVITY_RESUMED, IG),
            ),
            events
        )
    }

    @Test
    fun eventsBeforeOrAfterTheGapAreLeftOut() {
        add(IG, t0 - 1_000, RewardGapFiller.ACTIVITY_RESUMED)         // before the window
        add(OTHER, t0 + 5_000, RewardGapFiller.ACTIVITY_RESUMED)      // in the gap
        add("android", t0 + 400_000, RewardGapFiller.KEYGUARD_SHOWN)  // after the window

        val events = SystemUsageEventSource(context).events(t0, t0 + 300_000)

        assertEquals(listOf(UsageEventRecord(t0 + 5_000, RewardGapFiller.ACTIVITY_RESUMED, OTHER)), events)
    }

    @Test
    fun noHistoryGivesAnEmptyListNotAnError() {
        assertTrue(SystemUsageEventSource(context).events(t0, t0 + 300_000).isEmpty())
    }

    @Test
    fun aShutdownAndStartupInTheGapArePassedOn() {
        // A restart during the window counts as locking the screen and closing the app.
        add("android", t0 + 50_000, RewardGapFiller.DEVICE_SHUTDOWN)
        add("android", t0 + 90_000, RewardGapFiller.DEVICE_STARTUP)

        val types = SystemUsageEventSource(context).events(t0, t0 + 300_000).map { it.type }

        assertEquals(listOf(RewardGapFiller.DEVICE_SHUTDOWN, RewardGapFiller.DEVICE_STARTUP), types)
    }

    private companion object {
        const val IG = "com.instagram.android"
        const val OTHER = "com.google.android.apps.messaging"
    }
}
