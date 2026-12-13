package com.tealamore.kthd

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.tealamore.kthd.data.Task
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * When Android kills the tracking service and restarts it (START_STICKY), the intent that named
 * the task is gone. The service must pick up the task that is still active, or stop if there is
 * none, so nothing is tracked outside a task or logged against task -1.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskForegroundServiceRestartTest {

    private lateinit var context: Context
    private val realLookup = TaskForegroundService.activeTaskLookup

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, true)
    }

    @After
    fun tearDown() {
        TaskForegroundService.activeTaskLookup = realLookup
    }

    /** Runs main-thread work until [done] holds, for up to 5 seconds. */
    private fun waitUntil(done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aRestartPicksUpTheActiveTask() {
        TaskForegroundService.activeTaskLookup = { Task(id = 42, label = "Write chapter 2") }
        val service = Robolectric.buildService(TaskForegroundService::class.java).create().get()

        assertEquals(Service.START_STICKY, service.onStartCommand(null, Service.START_FLAG_REDELIVERY, 1))
        waitUntil { service.trackedTaskId == 42L }

        assertEquals(42L, service.trackedTaskId)
        assertFalse(shadowOf(service).isStoppedBySelf)
        // The session notification names the real task again, not a placeholder.
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        val session = shadowOf(manager).allNotifications.last { it.channelId == "active_task_channel" }
        assertEquals("Write chapter 2", session.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun aRestartWithNoActiveTaskStops() {
        TaskForegroundService.activeTaskLookup = { null }
        val service = Robolectric.buildService(TaskForegroundService::class.java).create().get()

        service.onStartCommand(null, 0, 1)
        waitUntil { shadowOf(service).isStoppedBySelf }

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(TaskForegroundService.NO_TASK, service.trackedTaskId)
    }

    @Test
    fun aRestartThatCantReadTheDatabaseStops() {
        TaskForegroundService.activeTaskLookup = { throw IllegalStateException("database unavailable") }
        val service = Robolectric.buildService(TaskForegroundService::class.java).create().get()

        service.onStartCommand(null, 0, 1)
        waitUntil { shadowOf(service).isStoppedBySelf }

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(TaskForegroundService.NO_TASK, service.trackedTaskId)
    }

    @Test
    fun aNormalStartUsesTheTaskInTheIntentWithoutALookup() {
        var lookedUp = false
        TaskForegroundService.activeTaskLookup = { lookedUp = true; null }
        val service = Robolectric.buildService(TaskForegroundService::class.java).create().get()
        val intent = Intent(context, TaskForegroundService::class.java).apply {
            putExtra("extra_task_label", "Coding Feature")
            putExtra("extra_task_id", 7L)
        }

        assertEquals(Service.START_STICKY, service.onStartCommand(intent, 0, 1))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(7L, service.trackedTaskId)
        assertFalse(lookedUp)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun aRestartWithoutConsentStopsBeforeLookingUpATask() {
        ConsentManager.setConsented(context, false)
        var lookedUp = false
        TaskForegroundService.activeTaskLookup = { lookedUp = true; Task(id = 42, label = "x") }
        val service = Robolectric.buildService(TaskForegroundService::class.java).create().get()

        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertFalse(lookedUp)
    }
}
