package com.tealamore.kthd

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPackageManager

/** Which apps count as the phone's home screen, so their runs never trigger a decision. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeScreenPackagesTest {

    private lateinit var context: Context
    private lateinit var shadowPm: ShadowPackageManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        shadowPm = shadowOf(context.packageManager)
    }

    private fun addHomeActivity(pkg: String, priority: Int = 0) {
        val component = ComponentName(pkg, "$pkg.Home")
        shadowPm.addActivityIfNotPresent(component)
        shadowPm.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addCategory(Intent.CATEGORY_DEFAULT)
                this.priority = priority
            }
        )
    }

    @Test
    fun theLauncherCountsAsTheHomeScreen() {
        addHomeActivity("com.google.android.apps.nexuslauncher")

        val home = TaskForegroundService.homeScreenPackages(context.packageManager)

        assertTrue("com.google.android.apps.nexuslauncher" in home)
    }

    @Test
    fun everyInstalledLauncherCounts() {
        addHomeActivity("com.google.android.apps.nexuslauncher")
        addHomeActivity("com.teslacoilsw.launcher")

        val home = TaskForegroundService.homeScreenPackages(context.packageManager)

        assertTrue("com.google.android.apps.nexuslauncher" in home)
        assertTrue("com.teslacoilsw.launcher" in home)
    }

    @Test
    fun settingsFallbackHomeDoesNotCount() {
        // Settings registers a low-priority home activity used only while the phone starts up.
        addHomeActivity("com.google.android.apps.nexuslauncher")
        addHomeActivity("com.android.settings", priority = -1000)

        val home = TaskForegroundService.homeScreenPackages(context.packageManager)

        assertEquals(setOf("com.google.android.apps.nexuslauncher"), home)
    }

    @Test
    fun noLauncherMeansNothingIsSkipped() {
        assertTrue(TaskForegroundService.homeScreenPackages(context.packageManager).isEmpty())
    }
}
