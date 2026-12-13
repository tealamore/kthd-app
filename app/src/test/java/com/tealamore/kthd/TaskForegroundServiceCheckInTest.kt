package com.tealamore.kthd

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The check-in notification, the one treatment the bandit decides on. Whether Android really
 * showed it is logged with every decision (`notification_shown`), so a wrong answer here would
 * mislabel study data, not just miss a notification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskForegroundServiceCheckInTest {

    private lateinit var context: Context
    private lateinit var service: TaskForegroundService
    private lateinit var manager: NotificationManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        service = Robolectric.buildService(TaskForegroundService::class.java).create().get()
        manager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    /** Calls the service's private showCheckInNotification. */
    private fun showCheckIn(): Boolean {
        val method = TaskForegroundService::class.java.getDeclaredMethod("showCheckInNotification")
        method.isAccessible = true
        return method.invoke(service) as Boolean
    }

    private fun checkIns() = shadowOf(manager).allNotifications.filter {
        it.channelId == "threshold_alert_channel"
    }

    @Test
    fun theCheckInIsShownWithTheSameNeutralTextEveryTime() {
        assertTrue(showCheckIn())

        val shown = checkIns().single()
        assertEquals("Quick check-in", shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(
            "You've been here a little while. Is this still what you want to be doing?",
            shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        )
        // Tapping it dismisses it, and it doesn't stay pinned like the session notification.
        assertTrue(shown.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertFalse(shown.flags and Notification.FLAG_ONGOING_EVENT != 0)
    }

    @Test
    fun theCheckInChannelIsCreatedAsHighImportance() {
        showCheckIn()

        val channel = manager.getNotificationChannel("threshold_alert_channel")
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
    }

    @Test
    fun withNotificationsTurnedOffNothingIsPostedAndItReportsNotShown() {
        shadowOf(manager).setNotificationsEnabled(false)

        assertFalse(showCheckIn())
        assertTrue(checkIns().isEmpty())
    }

    @Test
    fun aSecondCheckInReplacesTheFirstRatherThanStacking() {
        assertTrue(showCheckIn())
        assertTrue(showCheckIn())

        assertEquals(1, checkIns().size)
    }

    @Test
    fun theCheckInIsSeparateFromTheSessionNotification() {
        ConsentManager.setConsented(context, true)
        val start = Intent(context, TaskForegroundService::class.java).apply {
            putExtra("extra_task_label", "Write report")
            putExtra("extra_task_id", 3L)
        }
        service.onStartCommand(start, 0, 1)

        showCheckIn()

        // The session notification keeps its own low-importance channel and text.
        val session = shadowOf(service).lastForegroundNotification
        assertEquals("active_task_channel", session.channelId)
        assertEquals("Write report", session.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel("active_task_channel").importance)
        assertEquals(1, checkIns().size)
    }

    @Test
    fun aStickyRestartWithNoIntentStillShowsTheSessionNotification() {
        // Android restarts a START_STICKY service with a null intent after killing it.
        ConsentManager.setConsented(context, true)

        val result = service.onStartCommand(null, 0, 2)

        assertEquals(Service.START_STICKY, result)
        val session = shadowOf(service).lastForegroundNotification
        assertEquals("Active Task", session.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun aStickyRestartAfterConsentWasWithdrawnStopsTheService() {
        ConsentManager.setConsented(context, false)

        val result = service.onStartCommand(null, 0, 2)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    /** The activity a notification's tap opens, checked to be KTHD's main screen. */
    private fun assertTapOpensTheApp(notification: Notification) {
        val tap: PendingIntent? = notification.contentIntent
        assertNotNull("tapping the notification should open the app", tap)
        val shadow = shadowOf(tap)
        assertTrue(shadow.isActivityIntent)
        val opened = shadow.savedIntent
        assertEquals(MainActivity::class.java.name, opened.component?.className)
        assertEquals(Intent.ACTION_MAIN, opened.action)
        assertTrue(opened.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertTrue(opened.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun tappingTheCheckInOpensTheApp() {
        showCheckIn()

        assertTapOpensTheApp(checkIns().single())
    }

    @Test
    fun tappingTheSessionNotificationOpensTheApp() {
        ConsentManager.setConsented(context, true)
        val start = Intent(context, TaskForegroundService::class.java).apply {
            putExtra("extra_task_label", "Write report")
            putExtra("extra_task_id", 3L)
        }
        service.onStartCommand(start, 0, 1)

        assertTapOpensTheApp(shadowOf(service).lastForegroundNotification)
    }
}
