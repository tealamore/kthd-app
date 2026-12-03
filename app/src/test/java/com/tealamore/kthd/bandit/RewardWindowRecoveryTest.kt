package com.tealamore.kthd.bandit

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.network.RewardResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RewardWindowRecoveryTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var bandit: ResilientBandit
    private val backend = FakeBanditBackend()
    private val start = 1_700_000_000_000L
    private var now = start
    private var bootTime = 0L
    private val events = mutableListOf<UsageEventRecord>()
    private val queried = mutableListOf<Pair<Long, Long>>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(Job() + Dispatchers.IO)
        bandit = ResilientBandit(
            context, db, api = { backend }, scope = scope, clock = { now },
            scheduleBackgroundSync = {}, scheduleRewardWindowCheck = { _, _, _ -> }, triggerQueueSync = false
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun recovery() = RewardWindowRecovery(
        context, bandit, db,
        usageEvents = { from, to -> queried += from to to; events.filter { it.timestamp in from..to } },
        clock = { now },
        bootTime = { bootTime }
    )

    private suspend fun awaitBackgroundSyncs() {
        scope.coroutineContext.job.children.toList().forEach { it.join() }
    }

    private suspend fun awaiting(contextId: String, source: DecisionSource = DecisionSource.LOCAL, checkedAt: Long = start) {
        db.observationDao().insert(
            observation(contextId = contextId, source = source, timestamp = start, screenLocked = null, appClosed = null, timeToClose = null, status = ObservationStatus.AWAITING_REWARD)
                .copy(windowCheckedAt = checkedAt)
        )
    }

    @Test
    fun aWindowInterruptedByAForceQuitIsFinishedFromTheUsageHistory() = runBlocking {
        // Watched live for 30 s, then the app was killed. The participant left the app at 2:00.
        awaiting("ctx", checkedAt = start + 30_000)
        events += UsageEventRecord(start + 120_000, RewardGapFiller.ACTIVITY_RESUMED, "com.android.launcher")
        backend.onSync = { ContractExample.bandits }
        now = start + 600_000

        val running = recovery().recover()
        awaitBackgroundSyncs()

        assertTrue(running.isEmpty())
        assertEquals(listOf(start + 30_000 to start + 300_000), queried)
        val o = db.observationDao().get("ctx")!!
        assertEquals(ObservationStatus.DONE, o.status)
        assertEquals(true, o.appClosed)
        assertEquals(120, o.timeToClose)
        assertTrue(o.windowRecovered)
        // A local decision's reward is synced, never sent to /reward.
        assertTrue(backend.rewards.isEmpty())
        assertTrue(backend.syncs.single().observations.single().reward!!.windowRecovered)
    }

    @Test
    fun aRestartDuringTheWindowCountsAsLockedAndClosed() = runBlocking {
        awaiting("ctx", source = DecisionSource.BACKEND, checkedAt = start + 30_000)
        backend.onReward = { RewardResponse() }
        backend.onSync = { ContractExample.bandits }
        bootTime = start + 200_000
        now = start + 3_600_000 // the participant only opened the app an hour later

        recovery().recover()
        awaitBackgroundSyncs()

        val reward = backend.rewards.single()
        assertTrue(reward.screenLocked)
        assertTrue(reward.appClosed)
        assertEquals(200, reward.timeToClose)
        assertTrue(reward.windowRecovered)
    }

    @Test
    fun aWindowStillRunningIsFilledInButNotFinished() = runBlocking {
        awaiting("ctx", checkedAt = start + 30_000)
        events += UsageEventRecord(start + 45_000, RewardGapFiller.SCREEN_NON_INTERACTIVE, null)
        now = start + 100_000

        val running = recovery().recover()

        assertEquals(listOf("ctx"), running.map { it.contextId })
        val o = running.single()
        assertEquals(ObservationStatus.AWAITING_REWARD, o.status)
        assertTrue(o.windowScreenLocked)
        assertEquals(start + 100_000, o.windowCheckedAt)
        assertTrue(backend.syncs.isEmpty())
    }

    @Test
    fun aShortGapIsTheLiveMonitorsLagNotARecovery() = runBlocking {
        awaiting("ctx", checkedAt = start + 290_000)
        now = start + 310_000

        recovery().recover()

        val o = db.observationDao().get("ctx")!!
        assertEquals(ObservationStatus.PENDING_SYNC, o.status)
        assertFalse(o.windowRecovered)
    }

    @Test
    fun finishedWindowsAreLeftAlone() = runBlocking {
        db.observationDao().insert(observation(contextId = "done", status = ObservationStatus.DONE))
        now = start + 600_000

        assertTrue(recovery().recover().isEmpty())
        assertTrue(queried.isEmpty())
    }

    @Test
    fun nothingIsRecoveredWithoutConsent() = runBlocking {
        awaiting("ctx")
        ConsentManager.setConsented(context, false)
        now = start + 600_000

        recovery().recover()

        assertEquals(ObservationStatus.AWAITING_REWARD, db.observationDao().get("ctx")!!.status)
    }
}
