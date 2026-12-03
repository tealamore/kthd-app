package com.tealamore.kthd.integration

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.bandit.BanditMath
import com.tealamore.kthd.bandit.Bandits
import com.tealamore.kthd.bandit.ContextInput
import com.tealamore.kthd.bandit.ContractExample
import com.tealamore.kthd.bandit.FakeBanditBackend
import com.tealamore.kthd.bandit.FixedRandom
import com.tealamore.kthd.bandit.Posterior
import com.tealamore.kthd.bandit.ResilientBandit
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.network.DecisionResponse
import com.tealamore.kthd.network.RequestSyncManager
import com.tealamore.kthd.network.RewardResponse
import com.tealamore.kthd.network.httpError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The resilient bandit end to end: online decisions, losing the backend, deciding and learning
 * on the phone, and syncing what was learned once the backend is back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResilientBanditIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private val backend = FakeBanditBackend()
    private var backendUp = true
    private var serverBandits: Bandits = ContractExample.bandits

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(Job() + Dispatchers.IO)

        backend.onDecision = { if (backendUp) DecisionResponse(true, 0.7, 42, 7, 1) else throw httpError(503) }
        backend.onReward = { if (backendUp) RewardResponse() else throw httpError(503) }
        backend.onSync = { if (backendUp) serverBandits else throw httpError(503) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun awaitBackgroundSyncs() {
        scope.coroutineContext.job.children.toList().forEach { it.join() }
    }

    @Test
    fun offlineWorkIsDecidedLocallyAndSyncedWhenTheBackendReturns() = runBlocking {
        var retriesScheduled = 0
        val bandit = ResilientBandit(
            context, db, api = { backend }, scope = scope, random = FixedRandom(0.0),
            scheduleBackgroundSync = { retriesScheduled++ }, triggerQueueSync = false
        )
        val input = ContextInput(taskId = 1, targetPackage = "com.example.social", appType = "SOCIAL", continuousDuration = 61, focusedTask = true, switchCount = 2)

        // 1. Online: the backend decides, and the phone downloads the bandits.
        val online = bandit.decide(input)!!
        awaitBackgroundSyncs()
        assertEquals(DecisionSource.BACKEND, online.source)
        bandit.onRewardObserved(online.contextId, screenLocked = true, appClosed = true, timeToCloseSec = 30)
        awaitBackgroundSyncs()
        assertEquals(1, backend.rewards.size)

        // 2. The backend goes down: the phone decides with its local copies...
        backendUp = false
        val offline = bandit.decide(input)!!
        assertEquals(DecisionSource.LOCAL, offline.source)
        assertEquals(ContractExample.PROBABILITY, offline.probability, 1e-6)

        // ...and learns from the reward itself; the sync it tries fails and is retried later.
        bandit.onRewardObserved(offline.contextId, screenLocked = true, appClosed = true, timeToCloseSec = 45)
        awaitBackgroundSyncs()
        assertEquals("The reward of a local decision never goes to /reward", 1, backend.rewards.size)
        assertEquals(ObservationStatus.PENDING_SYNC, db.observationDao().get(offline.contextId)!!.status)
        assertTrue(retriesScheduled > 0)

        // The next offline decision already reflects that reward.
        val s = BanditMath.encodeContext(ContractExample.policy.features, "SOCIAL", true)
        val x = BanditMath.features(s, 1)
        val global = Posterior.of(ContractExample.global).apply { applyReward(x, 0.95, 1.0) }
        val participant = Posterior.of(ContractExample.participant).apply { applyReward(x, 0.95, 1.0) }
        val second = bandit.decide(input)!!
        assertEquals(BanditMath.notifyProbability(ContractExample.policy, global, participant, s), second.probability, 1e-12)

        // 3. The backend returns: the background retry uploads what was learned offline.
        backendUp = true
        serverBandits = ContractExample.globalOnly
        assertTrue(bandit.syncFinished())

        val sync = backend.syncs.last()
        assertEquals(listOf(offline.contextId), sync.observations.map { it.contextId })
        assertEquals("local", sync.observations.single().decision.source)
        assertArrayEquals(global.etaList().toDoubleArray(), sync.localBandits!!.global!!.eta.toDoubleArray(), 1e-12)
        assertArrayEquals(participant.etaList().toDoubleArray(), sync.localBandits!!.participant!!.eta.toDoubleArray(), 1e-12)
        assertEquals(ObservationStatus.DONE, db.observationDao().get(offline.contextId)!!.status)

        // The second offline decision's reward window is still running, so it waits for a later sync.
        assertEquals(ObservationStatus.AWAITING_REWARD, db.observationDao().get(second.contextId)!!.status)

        // 4. Decisions come from the backend again.
        assertEquals(DecisionSource.BACKEND, bandit.decide(input)!!.source)

        // The 503s were reported through the queue, once per failed direct request.
        val reported = mutableListOf<String>()
        val reporter = object : com.tealamore.kthd.network.FakeTaskApiService() {
            override suspend fun reportError(
                payload: com.tealamore.kthd.network.ErrorReportPayload,
                idempotencyKey: String
            ): com.tealamore.kthd.network.ErrorReportResponse {
                reported += payload.requestType
                return super.reportError(payload, idempotencyKey)
            }
        }
        RequestSyncManager.processPendingRequests(context, apiService = reporter, targetDb = db)
        assertEquals(listOf("DECISION", "BANDIT_SYNC", "DECISION"), reported)
    }
}
