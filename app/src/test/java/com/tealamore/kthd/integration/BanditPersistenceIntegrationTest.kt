package com.tealamore.kthd.integration

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.bandit.ContextInput
import com.tealamore.kthd.bandit.ContractExample
import com.tealamore.kthd.bandit.FakeBanditBackend
import com.tealamore.kthd.bandit.FixedRandom
import com.tealamore.kthd.bandit.LocalBandits
import com.tealamore.kthd.bandit.ResilientBandit
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.ObservationStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The local bandits and unsynced observations live in the on-disk database, so they survive the
 * app process dying (force quit, phone restart). Simulated here by closing the database and
 * opening it again with a fresh [ResilientBandit], as a new process would.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BanditPersistenceIntegrationTest {

    private lateinit var context: Context
    private val dbName = "bandit-persistence-test.db"
    private val backend = FakeBanditBackend()
    private val input = ContextInput(taskId = 1, targetPackage = "com.example.social", appType = "SOCIAL", continuousDuration = 61, focusedTask = true, switchCount = 2)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
        ConsentManager.setConsented(context, true)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    private fun openDb(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName).allowMainThreadQueries().build()

    private fun newBandit(db: AppDatabase, scope: CoroutineScope) = ResilientBandit(
        context, db, api = { backend }, scope = scope, random = FixedRandom(0.0),
        scheduleBackgroundSync = {}, triggerQueueSync = false
    )

    @Test
    fun localBanditsAndOfflineWorkSurviveTheProcessDying() = runBlocking {
        // First "process": download the bandits, then go offline and learn a reward locally.
        val firstDb = openDb()
        val firstScope = CoroutineScope(Job() + Dispatchers.IO)
        val first = newBandit(firstDb, firstScope)
        backend.onSync = { ContractExample.bandits }
        assertTrue(first.sync())

        backend.onSync = { throw java.io.IOException("offline") }
        val offline = first.decide(input)!!
        first.onRewardObserved(offline.contextId, screenLocked = true, appClosed = true, timeToCloseSec = 45)
        firstScope.coroutineContext.job.children.toList().forEach { it.join() }
        val learned = first.loadLocalBandits(firstDb.observationDao().getPendingSync())!!
            .notifyProbability("SOCIAL", true)
        firstDb.close() // the process dies

        // Second "process": nothing in memory, only what's on disk.
        val secondDb = openDb()
        val secondScope = CoroutineScope(Job() + Dispatchers.IO)
        val second = newBandit(secondDb, secondScope)

        val pending = secondDb.observationDao().getPendingSync()
        assertEquals(listOf(offline.contextId), pending.map { it.contextId })

        // Offline decisions still use the downloaded bandits plus the reward learned offline.
        val decision = second.decide(input)!!
        assertEquals(DecisionSource.LOCAL, decision.source)
        assertEquals(learned, decision.probability, 1e-12)
        assertEquals(LocalBandits.build(ContractExample.bandits, pending).notifyProbability("SOCIAL", true), decision.probability, 1e-12)

        // And the offline work is uploaded once the backend is back.
        backend.onSync = { ContractExample.bandits }
        assertTrue(second.sync())
        assertEquals(offline.contextId, backend.syncs.last().observations.single().contextId)
        assertEquals(ObservationStatus.DONE, secondDb.observationDao().get(offline.contextId)!!.status)
        secondDb.close()
    }

    @Test
    fun aRewardWindowSurvivesTheProcessDyingAndIsFinishedFromUsageHistory() = runBlocking {
        val start = 1_700_000_000_000L
        var now = start
        val firstDb = openDb()
        val first = ResilientBandit(
            context, firstDb, api = { backend }, clock = { now }, scheduleBackgroundSync = {},
            scheduleRewardWindowCheck = { _, _, _ -> }, triggerQueueSync = false
        )
        val decision = first.decide(input)!!
        now = start + 20_000
        first.recordWindowProgress(decision.contextId, screenLocked = false, appClosed = false, timeToCloseSec = 300, checkedAt = now)
        firstDb.close() // killed 20 s into the window

        // The phone restarts at 1:30; the app runs again 10 minutes later.
        now = start + 600_000
        val secondDb = openDb()
        val secondScope = CoroutineScope(Job() + Dispatchers.IO)
        val second = ResilientBandit(
            context, secondDb, api = { backend }, scope = secondScope, clock = { now }, scheduleBackgroundSync = {},
            scheduleRewardWindowCheck = { _, _, _ -> }, triggerQueueSync = false
        )
        backend.onSync = { ContractExample.bandits }
        com.tealamore.kthd.bandit.RewardWindowRecovery(
            context, second, secondDb, usageEvents = { _, _ -> emptyList() }, clock = { now }, bootTime = { start + 90_000 }
        ).recover()
        secondScope.coroutineContext.job.children.toList().forEach { it.join() }

        val observation = secondDb.observationDao().get(decision.contextId)!!
        assertEquals(ObservationStatus.DONE, observation.status)
        assertEquals(true, observation.screenLocked)
        assertEquals(90, observation.timeToClose)
        assertTrue(observation.windowRecovered)
        assertEquals(decision.contextId, backend.syncs.last().observations.single().contextId)
        secondDb.close()
    }
}
