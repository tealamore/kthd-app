package com.tealamore.kthd

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.tealamore.kthd.network.ApiClient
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
import org.robolectric.shadows.ShadowDialog
import android.os.Looper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsFragmentTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ApiClient.init(context)
    }

    @Test
    fun testDeviceIdProvider() {
        val deviceId = ApiClient.getDeviceId(context)
        assertNotNull(deviceId)
        assertTrue(deviceId.isNotEmpty())
    }

    @Test
    fun testDeleteParticipantPayloadCreation() {
        val payload = com.tealamore.kthd.network.DeleteParticipantPayload(deviceId = "participant_123")
        org.junit.Assert.assertEquals("participant_123", payload.deviceId)
    }

    @Test
    fun testSettingsFragmentViewCreation() {
        val activityController = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        val activity = activityController.get()
        val fragment = SettingsFragment()

        activity.supportFragmentManager.beginTransaction()
            .add(fragment, "SettingsFragment")
            .commitNow()

        assertTrue(fragment.isAdded)
        assertNotNull(fragment.view)
    }

    // Pilot participants must not see the study data stored on the phone (Dec 13 decision).
    @Test
    fun settingsShowsNoStoredTasksOrObservations() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val fragment = SettingsFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "SettingsFragment")
            .commitNow()

        val texts = allTexts(fragment.requireView())
        for (debugText in listOf("Database Debug", "Tasks", "Observations")) {
            assertTrue("Settings still shows \"$debugText\"", texts.none { it.contains(debugText) })
        }
        // Only the unenroll heading, its description, the Android ID and the delete button remain.
        assertEquals(4, texts.size)
    }

    private fun allTexts(view: View): List<String> = when (view) {
        is TextView -> listOf(view.text.toString())
        is ViewGroup -> (0 until view.childCount).flatMap { allTexts(view.getChildAt(it)) }
        else -> emptyList()
    }

    @Test
    fun deleteButtonAsksFirstAndCancelDeletesNothing() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_KTHD)
        val activity = controller.setup().get()
        val fragment = SettingsFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment, "SettingsFragment")
            .commitNow()

        fragment.requireView().findViewById<View>(R.id.button_delete_participant_data).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val title = dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.text.toString()
        assertEquals(context.getString(R.string.delete_data_dialog_title), title)

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(dialog.isShowing)
        // Still on Settings: nothing was deleted and no navigation happened.
        assertTrue(fragment.isAdded)
    }
}
