package com.tealamore.kthd

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The 10-second break rule, fed through the service's real usage-event path: Android's
 * resume and pause events, read from UsageStatsManager, reach [ContinuousUsageTracker] in
 * the right order and with their own timestamps. The tracker's own tests feed it directly,
 * so these catch a mistake in the wiring, such as a swapped event type or a pause that
 * isn't passed on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskForegroundServiceUsageEventsTest {

    private lateinit var service: TaskForegroundService
    private lateinit var usage: UsageStatsManager

    private val resumed = UsageEvents.Event.ACTIVITY_RESUMED
    private val paused = UsageEvents.Event.ACTIVITY_PAUSED

    @Before
    fun setup() {
        service = Robolectric.buildService(TaskForegroundService::class.java).create().get()
        usage = service.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    }

    @Test
    fun aSixSecondBreakThroughTwoAppsStillTriggersAfterFiveMinutes() {
        // Instagram, then launcher → Messages → launcher → Instagram, 6 seconds away in all.
        addEvents(
            IG to resumed at 0,
            IG to paused at 200_000,
            LAUNCHER to resumed at 200_500,
            LAUNCHER to paused at 201_000,
            MESSAGES to resumed at 201_500,
            MESSAGES to paused at 204_000,
            LAUNCHER to resumed at 204_500,
            LAUNCHER to paused at 205_500,
            IG to resumed at 206_000,
        )

        feed(updateForeground = true)

        val tracker = tracker()
        assertEquals(IG, tracker.activePackage)
        assertEquals(IG, currentForegroundPackage())
        // The run started at 0, so 5 minutes after that it triggers, break included.
        assertNull(tracker.checkTrigger(T0 + 299_999))
        assertEquals(IG, tracker.checkTrigger(T0 + 300_000))
        // Every app that came to the front counts, the first one included.
        assertEquals(5, tracker.switchCount)
    }

    @Test
    fun aBreakOneMillisecondOverTenSecondsStartsTheRunAgain() {
        addEvents(
            IG to resumed at 0,
            IG to paused at 200_000,
            LAUNCHER to resumed at 200_500,
            LAUNCHER to paused at 203_000,
            MESSAGES to resumed at 203_500,
            MESSAGES to paused at 209_500,
            IG to resumed at 210_001, // 10.001 s after leaving
        )

        feed(updateForeground = true)

        val tracker = tracker()
        assertEquals(IG, tracker.activePackage)
        // The new run began at 210.001 s, so 5 minutes from the first start is too early.
        assertNull(tracker.checkTrigger(T0 + 300_000))
        assertEquals(0L, tracker.continuousSeconds(T0 + 210_001))
        assertEquals(IG, tracker.checkTrigger(T0 + 510_001))
    }

    @Test
    fun eventsReadWhileLockedStillTimeTheBreakButLeaveNoForegroundApp() {
        // The locked and screen-off paths feed events without updating the foreground app.
        addEvents(
            IG to resumed at 0,
            IG to paused at 290_000,
            LAUNCHER to resumed at 291_000,
            LAUNCHER to paused at 295_000,
            IG to resumed at 299_000,
        )

        feed(updateForeground = false)

        assertNull(currentForegroundPackage())
        assertEquals(IG, tracker().checkTrigger(T0 + 300_000))
    }

    @Test
    fun aPauseFromAnotherAppDoesNotClearTheForegroundApp() {
        // Android can report the previous app's pause just after the next app's resume.
        addEvents(
            IG to resumed at 0,
            MESSAGES to resumed at 1_000,
            IG to paused at 1_001,
        )

        feed(updateForeground = true)

        assertEquals(MESSAGES, currentForegroundPackage())
        assertEquals(MESSAGES, tracker().activePackage)
    }

    private infix fun Pair<String, Int>.at(offsetMs: Long) = Triple(first, second, T0 + offsetMs)

    private fun addEvents(vararg events: Triple<String, Int, Long>) {
        val shadow = shadowOf(usage)
        events.forEach { (pkg, type, at) -> shadow.addEvent(pkg, at, type) }
    }

    /** Calls the service's private feedUsageEvents over the whole test window. */
    private fun feed(updateForeground: Boolean) {
        val method = TaskForegroundService::class.java.getDeclaredMethod(
            "feedUsageEvents",
            Long::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        method.isAccessible = true
        method.invoke(service, T0, T0 + 3_600_000, updateForeground)
    }

    private fun tracker(): ContinuousUsageTracker {
        val field = TaskForegroundService::class.java.getDeclaredField("usageTracker\$delegate")
        field.isAccessible = true
        return (field.get(service) as Lazy<*>).value as ContinuousUsageTracker
    }

    private fun currentForegroundPackage(): String? {
        val field = TaskForegroundService::class.java.getDeclaredField("currentForegroundPackage")
        field.isAccessible = true
        return field.get(service) as String?
    }

    private companion object {
        const val T0 = 1_700_000_000_000L
        const val IG = "com.instagram.android"
        const val MESSAGES = "com.google.android.apps.messaging"
        const val LAUNCHER = "com.google.android.apps.nexuslauncher"
    }
}
