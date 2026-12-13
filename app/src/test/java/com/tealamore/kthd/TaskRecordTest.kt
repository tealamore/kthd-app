package com.tealamore.kthd

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.tealamore.kthd.bandit.UsageEventRecord
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.RequestType
import com.tealamore.kthd.data.SyncStatus
import com.tealamore.kthd.data.Task
import com.tealamore.kthd.data.TaskStatus
import com.tealamore.kthd.network.ApiClient
import com.tealamore.kthd.network.FakeTaskApiService
import com.tealamore.kthd.network.RequestSyncManager
import com.tealamore.kthd.network.TaskPayload
import com.tealamore.kthd.network.TaskResponse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskRecordTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    private val categories = mapOf(
        "com.social" to "SOCIAL",
        "com.chat" to "SOCIAL",
        "com.video" to "VIDEO",
        "com.docs" to "PRODUCTIVITY"
    )
    private val categoryOf: (String) -> String = { categories[it] ?: "UNDEFINED" }
    private val ignored = setOf("com.tealamore.kthd", "com.launcher")

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        ConsentManager.setConsented(context, true)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun resumed(t: Long, pkg: String) = UsageEventRecord(t, 1, pkg)
    private fun paused(t: Long, pkg: String) = UsageEventRecord(t, 2, pkg)
    private fun screenOff(t: Long) = UsageEventRecord(t, 16, null)
    private fun locked(t: Long) = UsageEventRecord(t, 17, null)

    private fun seconds(events: List<UsageEventRecord>, start: Long = 0L, end: Long = 600_000L) =
        TaskRecord.appCategorySeconds(events, start, end, ignored, categoryOf)

    private fun completedTask(label: String = "Write the intro", focused: Boolean = true) = Task(
        id = 7L,
        label = label,
        focusedTask = focused,
        status = TaskStatus.COMPLETED,
        startedAt = 1_000_000L,
        completedAt = 1_600_000L
    )

    // --- seconds per app category -------------------------------------------------------

    @Test
    fun anAppCountsUntilTheNextAppComesToTheFront() {
        val result = seconds(listOf(resumed(0, "com.docs"), resumed(120_000, "com.video"), paused(180_000, "com.video")))
        assertEquals(mapOf("PRODUCTIVITY" to 120L, "VIDEO" to 60L), result)
    }

    @Test
    fun appsInTheSameCategoryAreAddedTogether() {
        val result = seconds(listOf(
            resumed(0, "com.social"), paused(30_000, "com.social"),
            resumed(30_000, "com.chat"), paused(75_000, "com.chat")
        ))
        assertEquals(mapOf("SOCIAL" to 75L), result)
    }

    @Test
    fun kthdAndTheHomeScreenAreLeftOut() {
        val result = seconds(listOf(
            resumed(0, "com.tealamore.kthd"), resumed(10_000, "com.launcher"),
            resumed(20_000, "com.docs"), paused(50_000, "com.docs")
        ))
        assertEquals(mapOf("PRODUCTIVITY" to 30L), result)
    }

    @Test
    fun screenOffAndLockStopTheCount() {
        val result = seconds(listOf(
            resumed(0, "com.video"), screenOff(40_000),
            resumed(100_000, "com.social"), locked(110_000)
        ))
        assertEquals(mapOf("VIDEO" to 40L, "SOCIAL" to 10L), result)
    }

    @Test
    fun anAppStillOpenWhenTheTaskEndsCountsUntilTheEnd() {
        val result = seconds(listOf(resumed(500_000, "com.video")), end = 600_000L)
        assertEquals(mapOf("VIDEO" to 100L), result)
    }

    @Test
    fun aPauseOfAnotherAppDoesNotStopTheCurrentOne() {
        val result = seconds(listOf(resumed(0, "com.docs"), paused(10_000, "com.video"), paused(60_000, "com.docs")))
        assertEquals(mapOf("PRODUCTIVITY" to 60L), result)
    }

    @Test
    fun eventsOutsideTheTaskAreIgnoredAndShortUseIsDropped() {
        val result = seconds(
            listOf(resumed(1_000, "com.video"), resumed(20_000, "com.docs"), paused(20_900, "com.docs")),
            start = 10_000L, end = 30_000L
        )
        assertEquals(emptyMap<String, Long>(), result)
    }

    @Test
    fun unorderedEventsAreSortedFirst() {
        val result = seconds(listOf(paused(90_000, "com.docs"), resumed(0, "com.docs")))
        assertEquals(mapOf("PRODUCTIVITY" to 90L), result)
    }

    // --- the payload --------------------------------------------------------------------

    @Test
    fun payloadCarriesTheNameAsTypedFocusAndTimes() {
        val payload = TaskRecord.payload("dev1", completedTask(), mapOf("VIDEO" to 5L))
        assertEquals(
            TaskPayload("dev1", 7L, "Write the intro", true, 1_000_000L, 1_600_000L, mapOf("VIDEO" to 5L)),
            payload
        )
    }

    @Test
    fun longNamesAreCutTo500Characters() {
        val payload = TaskRecord.payload("dev1", completedTask(label = "x".repeat(600)), emptyMap())
        assertEquals(500, payload.taskName.length)
    }

    @Test
    fun payloadUsesTheContractsFieldNames() {
        val gson = Gson()
        val json = gson.fromJson(gson.toJson(TaskRecord.payload("dev1", completedTask(), mapOf("VIDEO" to 5L))), JsonObject::class.java)
        assertEquals(
            setOf("device_id", "task_id", "task_name", "focused_task", "started_at", "completed_at", "app_category_seconds"),
            json.keySet()
        )
        assertEquals(5L, json.getAsJsonObject("app_category_seconds").get("VIDEO").asLong)
    }

    // --- queueing and sending -----------------------------------------------------------

    private suspend fun report(task: Task) = TaskRecord.report(
        context, task, db,
        usageEvents = { _, _ -> listOf(resumed(1_000_000L, "com.docs"), paused(1_300_000L, "com.docs")) },
        ignoredPackages = ignored,
        categoryOf = categoryOf,
        triggerSync = false
    )

    @Test
    fun aCompletedTaskIsQueuedAndSent() = runBlocking {
        report(completedTask())

        val queued = db.pendingRequestDao().getAllRequests()
        assertEquals(1, queued.size)
        assertEquals(RequestType.TASK, queued[0].requestType)

        val sent = mutableListOf<Pair<TaskPayload, String>>()
        val api = object : FakeTaskApiService() {
            override suspend fun sendTask(payload: TaskPayload, idempotencyKey: String): TaskResponse {
                sent += payload to idempotencyKey
                return TaskResponse(success = true)
            }
        }
        RequestSyncManager.processPendingRequests(context, baseDelayMs = 1L, apiService = api, targetDb = db)

        assertEquals(1, sent.size)
        val (payload, key) = sent[0]
        assertEquals(ApiClient.getDeviceId(context), payload.deviceId)
        assertEquals(mapOf("PRODUCTIVITY" to 300L), payload.appCategorySeconds)
        assertEquals(queued[0].idempotencyKey, key)
        assertEquals(SyncStatus.SYNCED, db.pendingRequestDao().getById(queued[0].id)!!.syncStatus)
    }

    @Test
    fun nothingIsQueuedWithoutConsent() = runBlocking {
        ConsentManager.setConsented(context, false)
        report(completedTask())
        assertTrue(db.pendingRequestDao().getAllRequests().isEmpty())
    }

    @Test
    fun aTaskThatIsNotCompletedIsNotQueued() = runBlocking {
        report(completedTask().copy(status = TaskStatus.ACTIVE, completedAt = null))
        assertTrue(db.pendingRequestDao().getAllRequests().isEmpty())
    }
}
