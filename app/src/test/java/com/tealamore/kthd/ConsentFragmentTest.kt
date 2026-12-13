package com.tealamore.kthd

import android.content.Context
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ConsentFragmentTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, false)
    }

    @Test
    fun testConsentManagerInitialState() {
        assertFalse(ConsentManager.hasConsented(context))
    }

    @Test
    fun testConsentManagerSetConsented() {
        ConsentManager.setConsented(context, true)
        assertTrue(ConsentManager.hasConsented(context))
    }

    @Test
    fun testConsentFragmentLifecycleAndViews() {
        val activityController = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        val activity = activityController.get()
        val fragment = ConsentFragment()

        activity.supportFragmentManager.beginTransaction()
            .add(fragment, "ConsentFragment")
            .commitNow()

        assertTrue(fragment.isAdded)
        assertNotNull(fragment.view)
    }
    @Test
    fun consentScreenShowsTheStudyConsentForm() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val fragment = ConsentFragment()
        activity.supportFragmentManager.beginTransaction()
            .add(fragment, "ConsentFragment")
            .commitNow()

        val title = fragment.requireView().findViewById<TextView>(R.id.text_consent_title).text.toString()
        val body = fragment.requireView().findViewById<TextView>(R.id.text_consent_body).text.toString()

        assertEquals("Informed Consent Form", title)
        assertTrue(body.startsWith(
            "Project Title: On the Usage of Mobile Health Technology to Improve Task Engagement for ADHD Adults"
        ))
        assertTrue(body.contains("you must use the data deletion function within the mobile application"))
        assertTrue(body.trimEnd().endsWith("I give my consent to participate in this research study."))
        // The old placeholder text said consent is withdrawn by uninstalling, which leaves the
        // participant's data on the server.
        assertFalse(body.contains("uninstall", ignoreCase = true))
    }
}
