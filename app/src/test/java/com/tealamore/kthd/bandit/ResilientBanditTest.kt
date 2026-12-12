package com.tealamore.kthd.bandit

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.ParticipantDataDeletion
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.BanditSnapshot
import com.tealamore.kthd.data.DecisionSource
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.data.RequestType
import com.tealamore.kthd.network.ApiClient
import com.tealamore.kthd.network.DecisionResponse
import com.tealamore.kthd.network.ErrorReportPayload
import com.tealamore.kthd.network.RewardResponse
import com.tealamore.kthd.network.httpError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ResilientBanditTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var backend: FakeBanditBackend
    private lateinit var scope: CoroutineScope
    private lateinit var bandit: ResilientBandit
    private val random = FixedRandom(0.0)
    private var now = 1_700_000_000_000L
    private var backgroundSyncsScheduled = 0
    private val windowChecks = mutableListOf<Pair<String, Long>>()

    private val input = ContextInput(taskId = 101, targetPackage = "com.example.social", appType = "SOCIAL", continuousDuration = 64, focusedTask = true, switchCount = 3)

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        backend = FakeBanditBackend()
        scope = CoroutineScope(Job() + Dispatchers.IO)
        bandit = newBandit()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun newBandit(decisionTimeoutMs: Long = ResilientBandit.DECISION_TIMEOUT_MS) = ResilientBandit(
        context = context,
        db = db,
        api = { backend },
        scope = scope,
        clock = { now },
        random = random,
        decisionTimeoutMs = decisionTimeoutMs,
        scheduleBackgroundSync = { backgroundSyncsScheduled++ },
        scheduleRewardWindowCheck = { _, contextId, endsAt -> windowChecks += contextId to endsAt },
        triggerQueueSync = false
    )

    /** Waits for syncs started in the background by [ResilientBandit.requestSync]. */
    private suspend fun awaitBackgroundSyncs() {
        scope.coroutineContext.job.children.toList().forEach { it.join() }
    }

    private suspend fun storeSnapshot(bandits: Bandits = ContractExample.bandits) =
        db.banditSnapshotDao().save(BanditSnapshot(banditsJson = Gson().toJson(bandits), receivedAt = now))

    private suspend fun storedSnapshot(): Bandits? =
        db.banditSnapshotDao().get()?.let { Gson().fromJson(it.banditsJson, Bandits::class.java) }

    private suspend fun errorReports(): List<ErrorReportPayload> =
        db.pendingRequestDao().getAllRequests()
            .filter { it.requestType == RequestType.ERROR_REPORT }
            .map { Gson().fromJson(it.payloadJson, ErrorReportPayload::class.java) }

    private fun backendOnline(notify: Boolean = true, probability: Double = 0.7) {
        backend.onDecision = { DecisionResponse(notify, probability, 42, 7, 1) }
        backend.onReward = { RewardResponse() }
        backend.onSync = { ContractExample.bandits }
    }

    // --- decisions -----------------------------------------------------------------------

    @Test
    fun anOnlineDecisionComesFromTheBackendAndFetchesTheBandits() = runBlocking {
        backendOnline(notify = true, probability = 0.7)

        val decision = bandit.decide(input)!!
        awaitBackgroundSyncs()

        assertEquals(DecisionSource.BACKEND, decision.source)
        assertTrue(decision.notify)
        assertEquals(0.7, decision.probability, 0.0)

        val sent = backend.decisions.single()
        assertEquals(decision.contextId, sent.contextId)
        assertEquals("SOCIAL", sent.appType)
        assertTrue(sent.focusedTask)
        assertEquals(64L, sent.continuousDuration)

        val observation = db.observationDao().get(decision.contextId)!!
        assertEquals(ObservationStatus.AWAITING_REWARD, observation.status)
        assertEquals(42L, observation.globalVersion)
        assertEquals(7L, observation.participantVersion)

        // The follow-up sync is a plain download, and its bandits are stored.
        val sync = backend.syncs.single()
        assertTrue(sync.observations.isEmpty())
        assertNull(sync.localBandits)
        assertEquals(ContractExample.bandits, storedSnapshot())
    }

    @Test
    fun withNoBanditsAnOfflineDecisionNotifiesWithProbabilityOneHalf() = runBlocking {
        random.value = 0.49
        val notified = bandit.decide(input)!!
        random.value = 0.51
        val notNotified = bandit.decide(input)!!

        assertEquals(DecisionSource.LOCAL, notified.source)
        assertEquals(0.5, notified.probability, 0.0)
        assertTrue(notified.notify)
        assertFalse(notNotified.notify)

        val observation = db.observationDao().get(notified.contextId)!!
        assertNull(observation.globalVersion)
        assertNull(observation.participantVersion)
        assertTrue("A failed decision doesn't trigger a sync", backend.syncs.isEmpty())
        assertTrue("Network failures aren't reported", errorReports().isEmpty())
    }

    @Test
    fun anOfflineDecisionUsesTheLocalBandits() = runBlocking {
        storeSnapshot()
        random.value = 0.55

        val decision = bandit.decide(input)!!

        assertEquals(DecisionSource.LOCAL, decision.source)
        assertEquals(ContractExample.PROBABILITY, decision.probability, 1e-6)
        assertTrue(decision.notify) // 0.55 < 0.5530
        val observation = db.observationDao().get(decision.contextId)!!
        assertEquals(42L, observation.globalVersion)
        assertEquals(7L, observation.participantVersion)
    }

    @Test
    fun withoutAParticipantBanditAnOfflineDecisionUsesTheGlobalOneAlone() = runBlocking {
        storeSnapshot(ContractExample.globalOnly)

        val decision = bandit.decide(input)!!

        assertEquals(ContractExample.GLOBAL_ONLY_PROBABILITY, decision.probability, 1e-6)
        assertNull(db.observationDao().get(decision.contextId)!!.participantVersion)
    }

    @Test
    fun anOfflineDecisionIncludesRewardsLearnedOffline() = runBlocking {
        storeSnapshot()
        db.observationDao().insert(observation(contextId = "earlier"))

        val decision = bandit.decide(input)!!

        val expected = LocalBandits.build(ContractExample.bandits, listOf(observation(contextId = "earlier")))
            .notifyProbability("SOCIAL", true)
        assertEquals(expected, decision.probability, 1e-12)
        assertTrue(kotlin.math.abs(expected - ContractExample.PROBABILITY) > 1e-3)
    }

    @Test
    fun aDecisionThatTimesOutIsMadeLocallyAndNotReported() = runBlocking {
        backend.onDecision = { delay(5_000); DecisionResponse(true, 0.7, 42, 7, 1) }
        bandit = newBandit(decisionTimeoutMs = 100)

        val decision = bandit.decide(input)!!

        assertEquals(DecisionSource.LOCAL, decision.source)
        assertTrue(errorReports().isEmpty())
    }

    @Test
    fun aDecisionServerErrorIsMadeLocallyAndReported() = runBlocking {
        backend.onDecision = { throw httpError(500, """{"error":"boom"}""") }

        val decision = bandit.decide(input)!!

        assertEquals(DecisionSource.LOCAL, decision.source)
        val report = errorReports().single()
        assertEquals("DECISION", report.requestType)
        assertEquals("POST /decision", report.endpoint)
        assertEquals(500, report.httpStatus)
        assertFalse(report.willRetry)
        assertTrue(report.requestBody.contains(decision.contextId))
    }

    @Test
    fun nothingIsDecidedOrSentWithoutConsent() = runBlocking {
        backendOnline()
        ConsentManager.setConsented(context, false)

        assertNull(bandit.decide(input))
        assertTrue(backend.decisions.isEmpty())
        assertTrue(db.observationDao().getAll().isEmpty())
    }

    // --- rewards -------------------------------------------------------------------------

    @Test
    fun theRewardOfABackendDecisionGoesToTheRewardEndpoint() = runBlocking {
        backendOnline()
        val decision = bandit.decide(input)!!
        awaitBackgroundSyncs()

        bandit.onRewardObserved(decision.contextId, screenLocked = true, appClosed = true, timeToCloseSec = 45)
        awaitBackgroundSyncs()

        val reward = backend.rewards.single()
        assertEquals(decision.contextId, reward.contextId)
        assertEquals(45, reward.timeToClose)
        val observation = db.observationDao().get(decision.contextId)!!
        assertEquals(ObservationStatus.DONE, observation.status)
        assertEquals(45, observation.timeToClose)
        // A successful reward fetches fresh bandits; there was nothing to upload.
        assertEquals(2, backend.syncs.size)
        assertTrue(backend.syncs.last().observations.isEmpty())
    }

    @Test
    fun aRewardThatCantBeDeliveredIsAppliedLocallyAndSynced() = runBlocking {
        backendOnline()
        val decision = bandit.decide(input)!!
        awaitBackgroundSyncs()

        backend.onReward = { throw IOException("offline") }
        backend.onSync = { throw IOException("offline") }
        bandit.onRewardObserved(decision.contextId, screenLocked = false, appClosed = true, timeToCloseSec = 120)
        awaitBackgroundSyncs()

        assertEquals(ObservationStatus.PENDING_SYNC, db.observationDao().get(decision.contextId)!!.status)
        assertEquals("A background retry is scheduled", 1, backgroundSyncsScheduled)

        backend.onSync = { ContractExample.bandits }
        assertTrue(bandit.sync())

        val uploaded = backend.syncs.last().observations.single()
        assertEquals(decision.contextId, uploaded.contextId)
        assertEquals("backend", uploaded.decision.source)
        assertEquals(120, uploaded.reward!!.timeToClose)
        assertEquals(ObservationStatus.DONE, db.observationDao().get(decision.contextId)!!.status)
    }

    @Test
    fun theRewardOfALocalDecisionIsNeverSentToTheRewardEndpoint() = runBlocking {
        storeSnapshot()
        val decision = bandit.decide(input)!!

        backend.onReward = { RewardResponse() }
        backend.onSync = { ContractExample.globalOnly }
        bandit.onRewardObserved(decision.contextId, screenLocked = true, appClosed = true, timeToCloseSec = 45)
        awaitBackgroundSyncs()

        assertTrue(backend.rewards.isEmpty())
        val sync = backend.syncs.single()
        val uploaded = sync.observations.single()
        assertEquals("local", uploaded.decision.source)
        assertEquals(decision.probability, uploaded.decision.probability, 0.0)
        assertEquals(42L, uploaded.decision.globalVersion)
        assertTrue(uploaded.reward!!.screenLocked)

        // The local copies sent along are the snapshot with this reward applied.
        val x = BanditMath.features(BanditMath.encodeContext(ContractExample.policy.features, "SOCIAL", true), if (decision.notify) 1 else 0)
        val expected = Posterior.of(ContractExample.global).apply { applyReward(x, 0.95, 1.0) }
        assertEquals(42L, sync.localBandits!!.global!!.baseVersion)
        assertArrayEquals(expected.etaList().toDoubleArray(), sync.localBandits!!.global!!.eta.toDoubleArray(), 1e-12)

        assertEquals(ObservationStatus.DONE, db.observationDao().get(decision.contextId)!!.status)
        assertEquals(ContractExample.globalOnly, storedSnapshot())
    }

    @Test
    fun rewardsAfterConsentIsWithdrawnAreIgnored() = runBlocking {
        val decision = bandit.decide(input)!!
        ConsentManager.setConsented(context, false)

        bandit.onRewardObserved(decision.contextId, true, true, 45)

        assertEquals(ObservationStatus.AWAITING_REWARD, db.observationDao().get(decision.contextId)!!.status)
    }

    // --- sync ----------------------------------------------------------------------------

    @Test
    fun aFailedSyncKeepsObservationsPendingAndSchedulesARetry() = runBlocking {
        db.observationDao().insert(observation())

        assertFalse(bandit.sync())

        assertEquals(ObservationStatus.PENDING_SYNC, db.observationDao().get("ctx-1")!!.status)
        assertEquals(1, backgroundSyncsScheduled)
        assertFalse(bandit.syncFinished())
    }

    @Test
    fun aFailedDownloadWithNothingPendingIsNotRetried() = runBlocking {
        assertFalse(bandit.sync())
        assertEquals(0, backgroundSyncsScheduled)
        assertTrue(bandit.syncFinished())
    }

    @Test
    fun invalidBanditsAreRejectedAndReported() = runBlocking {
        storeSnapshot()
        db.observationDao().insert(observation())
        val wrongSize = ContractExample.bandits.copy(policy = ContractExample.policy.copy(features = FeatureSpec(listOf("SOCIAL"))))
        backend.onSync = { wrongSize }

        assertFalse(bandit.sync())

        assertEquals(ContractExample.bandits, storedSnapshot())
        assertEquals(ObservationStatus.PENDING_SYNC, db.observationDao().get("ctx-1")!!.status)
        val report = errorReports().single()
        assertEquals("BANDIT_SYNC", report.requestType)
        assertEquals("POST /bandit/sync", report.endpoint)
        assertNull(report.httpStatus)
        assertEquals("InvalidBanditsException", report.errorType)
    }

    @Test
    fun anObservationThatChangesDuringASyncStaysPending() = runBlocking {
        db.observationDao().insert(observation(contextId = "a"))
        db.observationDao().insert(observation(contextId = "b", timestamp = now + 1))
        backend.onSync = {
            db.observationDao().update(observation(contextId = "b", timestamp = now + 1, timeToClose = 10))
            ContractExample.bandits
        }

        assertTrue(bandit.sync())

        assertEquals(ObservationStatus.DONE, db.observationDao().get("a")!!.status)
        assertEquals(ObservationStatus.PENDING_SYNC, db.observationDao().get("b")!!.status)
    }

    @Test
    fun observationsAreUploadedOldestFirst() = runBlocking {
        db.observationDao().insert(observation(contextId = "newer", timestamp = now + 10))
        db.observationDao().insert(observation(contextId = "older", timestamp = now))
        backend.onSync = { ContractExample.bandits }

        bandit.sync()

        assertEquals(listOf("older", "newer"), backend.syncs.single().observations.map { it.contextId })
    }

    // --- batches: the backend takes at most 2,000 observations per sync ---------------------

    /** Inserts [count] pending observations with real-looking ids, oldest first. */
    private suspend fun insertBacklog(count: Int): List<String> {
        val ids = List(count) { i -> "%08d-0000-4000-8000-000000000000".format(i) }
        db.withTransaction {
            ids.forEachIndexed { i, id -> db.observationDao().insert(observation(contextId = id, timestamp = now + i)) }
        }
        return ids
    }

    @Test
    fun aBacklogOfExactlyOneBatchGoesInOneSync() = runBlocking {
        insertBacklog(ResilientBandit.MAX_OBSERVATIONS_PER_SYNC)
        backend.onSync = { ContractExample.bandits }

        assertTrue(bandit.sync())

        assertEquals(listOf(2_000), backend.syncs.map { it.observations.size })
        assertTrue(db.observationDao().getPendingSync().isEmpty())
    }

    @Test
    fun aBiggerBacklogGoesInBatchesOldestFirst() = runBlocking {
        val ids = insertBacklog(4_500)
        backend.onSync = { ContractExample.bandits }

        assertTrue(bandit.sync())

        assertEquals(listOf(2_000, 2_000, 500), backend.syncs.map { it.observations.size })
        assertEquals(ids, backend.syncs.flatMap { it.observations }.map { it.contextId })
        assertTrue(db.observationDao().getPendingSync().isEmpty())
        assertTrue(bandit.syncFinished())
    }

    @Test
    fun aFailedSecondBatchKeepsOnlyItsObservationsPending() = runBlocking {
        val ids = insertBacklog(2_001)
        backend.onSync = {
            if (backend.syncs.size == 1) ContractExample.bandits else throw IOException("offline")
        }

        assertFalse(bandit.sync())

        assertEquals(listOf(ids.last()), db.observationDao().getPendingSync().map { it.contextId })
        assertEquals(ObservationStatus.DONE, db.observationDao().get(ids.first())!!.status)
        assertEquals(1, backgroundSyncsScheduled)
    }

    @Test
    fun eachBatchCarriesTheLocalBanditsWithOnlyThatBatchsRewards() = runBlocking {
        storeSnapshot()
        insertBacklog(2_001)
        val firstBatch = db.observationDao().getPendingSync().take(2_000)
        val allPending = db.observationDao().getPendingSync()
        backend.onSync = { ContractExample.bandits }

        bandit.sync()

        assertEquals(LocalBandits.build(ContractExample.bandits, firstBatch).toPayload(), backend.syncs[0].localBandits)
        assertFalse(LocalBandits.build(ContractExample.bandits, allPending).toPayload() == backend.syncs[0].localBandits)
    }

    @Test
    fun aFullBatchFitsTheBackendsOneMegabyteLimit() = runBlocking {
        storeSnapshot()
        insertBacklog(2_000)
        backend.onSync = { ContractExample.bandits }

        bandit.sync()

        // Sent exactly as Retrofit sends it. The study's bandits (p = 22) add about 20 KB more
        // than this example's (p = 8), so leave that much room under 1 MiB.
        val bytes = ApiClient.gson.toJson(backend.syncs.single()).toByteArray().size
        assertTrue("a full batch is $bytes bytes", bytes < 1024 * 1024 - 32 * 1024)
    }

    @Test
    fun aDeletionDuringASyncDoesNotBringDataBack() = runBlocking {
        storeSnapshot(ContractExample.globalOnly)
        db.observationDao().insert(observation())
        backend.onSync = {
            ParticipantDataDeletion.deleteAllData(context, db, triggerSync = false)
            ConsentManager.setConsented(context, true) // re-consents straight away
            ContractExample.bandits
        }

        bandit.sync()

        assertNull(db.banditSnapshotDao().get())
        assertTrue(db.observationDao().getAll().isEmpty())
    }

    @Test
    fun aDeletionDuringADecisionDoesNotRecordIt() = runBlocking {
        backend.onDecision = {
            ParticipantDataDeletion.deleteAllData(context, db, triggerSync = false)
            DecisionResponse(true, 0.7, 42, 7, 1)
        }

        assertNull(bandit.decide(input))
        assertTrue(db.observationDao().getAll().isEmpty())
    }

    @Test
    fun storedBanditsThatCantBeReadAreIgnored() = runBlocking {
        db.banditSnapshotDao().save(BanditSnapshot(banditsJson = "{not json", receivedAt = now))

        val decision = bandit.decide(input)!!

        assertEquals(0.5, decision.probability, 0.0)
        assertNotNull(db.observationDao().get(decision.contextId))
    }

    // --- reward window and study log -------------------------------------------------------

    @Test
    fun everyDecisionStartsAPersistedRewardWindowWithACheckAtItsEnd() = runBlocking {
        val decision = bandit.decide(input)!!

        val observation = db.observationDao().get(decision.contextId)!!
        assertEquals("com.example.social", observation.targetPackage)
        assertEquals(now, observation.windowStartedAt)
        assertEquals(listOf(decision.contextId to now + 300_000L), windowChecks)
    }

    @Test
    fun windowProgressIsMergedAndNeverLost() = runBlocking {
        val decision = bandit.decide(input)!!
        val id = decision.contextId

        bandit.recordWindowProgress(id, screenLocked = false, appClosed = true, timeToCloseSec = 40, checkedAt = now + 50_000)
        // A stale write (e.g. from a monitor that hadn't noticed the close yet) can't undo it.
        bandit.recordWindowProgress(id, screenLocked = true, appClosed = false, timeToCloseSec = 300, checkedAt = now + 20_000)
        bandit.recordWindowProgress(id, screenLocked = false, appClosed = true, timeToCloseSec = 30, checkedAt = now + 10_000, recovered = true)

        val o = db.observationDao().get(id)!!
        assertTrue(o.windowScreenLocked)
        assertTrue(o.windowAppClosed)
        assertEquals("The earliest close wins", 30, o.windowTimeToClose)
        assertEquals(now + 50_000, o.windowCheckedAt)
        assertTrue(o.windowRecovered)
    }

    @Test
    fun finishingAWindowUsesTheStoredProgressAndOnlyCountsOnce() = runBlocking {
        backendOnline()
        val decision = bandit.decide(input)!!
        awaitBackgroundSyncs()
        bandit.recordWindowProgress(decision.contextId, true, true, 25, now + 300_000)

        bandit.finishRewardWindow(decision.contextId)
        bandit.finishRewardWindow(decision.contextId)
        awaitBackgroundSyncs()

        val reward = backend.rewards.single()
        assertTrue(reward.screenLocked)
        assertEquals(25, reward.timeToClose)
    }

    @Test
    fun theStudyLogFieldsReachTheBackend() = runBlocking {
        backendOnline()
        val online = bandit.decide(input)!!
        awaitBackgroundSyncs()
        bandit.recordNotificationShown(online.contextId, false)
        bandit.recordWindowProgress(online.contextId, false, true, 12, now + 300_000, recovered = true)
        bandit.finishRewardWindow(online.contextId)
        awaitBackgroundSyncs()

        val reward = backend.rewards.single()
        assertEquals(false, reward.notificationShown)
        assertEquals(now, reward.windowStartedAt)
        assertTrue(reward.windowRecovered)
        assertEquals(1L, db.observationDao().get(online.contextId)!!.policyVersion)

        // The same fields go with an offline observation in the sync.
        backend.onDecision = { throw IOException("offline") }
        storeSnapshot()
        val offline = bandit.decide(input)!!
        bandit.recordNotificationShown(offline.contextId, true)
        bandit.finishRewardWindow(offline.contextId)
        awaitBackgroundSyncs()

        val uploaded = backend.syncs.last().observations.single { it.contextId == offline.contextId }
        assertEquals(true, uploaded.decision.notificationShown)
        assertEquals(1L, uploaded.decision.policyVersion)
        assertEquals(now, uploaded.reward!!.windowStartedAt)
        assertFalse(uploaded.reward!!.windowRecovered)
    }
}
