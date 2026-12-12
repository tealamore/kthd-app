package com.tealamore.kthd.bandit

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.tealamore.kthd.ConsentManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The back-up check that finishes a reward window when the live monitor couldn't (app killed,
 * phone restarted). If it ran too early it would finish windows the monitor is still watching;
 * if it were dropped or doubled, a window could stay open forever or be checked twice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RewardWindowWorkerTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build()
        )
    }

    private fun work(contextId: String): List<WorkInfo> =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(RewardWindowWorker.uniqueWorkName(contextId)).get()

    @Test
    fun theCheckRunsThirtySecondsAfterTheWindowEnds() {
        val before = System.currentTimeMillis()
        RewardWindowWorker.schedule(context, "c1", windowEndsAt = before + 300_000)
        val after = System.currentTimeMillis()

        val delay = work("c1").single().initialDelayMillis
        assertTrue("delay $delay", delay in (before + 330_000 - after)..330_000)
    }

    @Test
    fun aWindowThatEndedLongAgoIsCheckedStraightAwayNotWithANegativeDelay() {
        RewardWindowWorker.schedule(context, "old", windowEndsAt = System.currentTimeMillis() - 3_600_000)

        assertEquals(0L, work("old").single().initialDelayMillis)
    }

    @Test
    fun schedulingTheSameWindowAgainKeepsTheFirstCheck() {
        val now = System.currentTimeMillis()
        RewardWindowWorker.schedule(context, "c1", windowEndsAt = now + 300_000)
        val first = work("c1").single().id

        // A later schedule (e.g. after an app restart) must not push the check back.
        RewardWindowWorker.schedule(context, "c1", windowEndsAt = now + 3_600_000)

        val infos = work("c1")
        assertEquals(1, infos.size)
        assertEquals(first, infos.single().id)
        assertTrue(infos.single().initialDelayMillis <= 330_000)
    }

    @Test
    fun eachWindowGetsItsOwnCheck() {
        val now = System.currentTimeMillis()
        RewardWindowWorker.schedule(context, "c1", windowEndsAt = now + 300_000)
        RewardWindowWorker.schedule(context, "c2", windowEndsAt = now + 300_000)

        assertEquals(1, work("c1").size)
        assertEquals(1, work("c2").size)
        assertTrue(work("c1").single().id != work("c2").single().id)
    }

    @Test
    fun theCheckNeedsNoNetwork() {
        // Offline, the reward is learned locally and synced later, so the check must still run.
        RewardWindowWorker.schedule(context, "c1", windowEndsAt = System.currentTimeMillis())

        val info = work("c1").single()
        assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
    }

    @Test
    fun withoutConsentTheWorkerSucceedsWithoutDoingAnything() {
        ConsentManager.setConsented(context, false)
        val worker = TestListenableWorkerBuilder<RewardWindowWorker>(context).build()

        val result = runBlocking { worker.doWork() }

        // Success, not retry: a participant who withdrew must not be retried forever.
        assertEquals(ListenableWorker.Result.success(), result)
    }
}
