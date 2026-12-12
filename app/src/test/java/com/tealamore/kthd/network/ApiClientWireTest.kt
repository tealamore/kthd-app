package com.tealamore.kthd.network

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tealamore.kthd.BuildConfig
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What actually goes on the wire from [ApiClient]: the headers its own HTTP client adds, and
 * request bodies whose field names match what the server reads (app/schemas.py on the server).
 * A field renamed on one side only would make the server drop or refuse every request, so the
 * expected names here are copied from the server, not from this app's models.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ApiClientWireTest {

    private lateinit var context: Context
    private val gson = ApiClient.gson

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
    }

    // --- Headers from ApiClient's own client -------------------------------------------------

    /** ApiClient's real client, with a fake server added after its own interceptors. */
    private fun send(path: String): Request {
        val field = ApiClient::class.java.getDeclaredField("client")
        field.isAccessible = true
        val real = field.get(ApiClient) as OkHttpClient
        var seen: Request? = null
        val fakeServer = Interceptor { chain ->
            seen = chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{}".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = real.newBuilder().addInterceptor(fakeServer).build()
        val body = """{"device_id":"x"}""".toRequestBody("application/json".toMediaType())
        client.newCall(Request.Builder().url("http://backend.test/$path").post(body).build()).execute().close()
        return seen!!
    }

    @Test
    fun everyRequestCarriesThisPhonesAndroidIdAsTheDeviceId() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "8f3a21b4c5e67890")
        ApiClient.init(context)

        val request = send("decision")

        assertEquals("8f3a21b4c5e67890", request.header("X-Device-ID"))
        assertEquals(ApiClient.getDeviceId(context), request.header("X-Device-ID"))
    }

    @Test
    fun theApiKeyHeaderIsSentOnlyWhenTheBuildHasAKey() {
        ApiClient.init(context)

        val request = send("reward")

        if (BuildConfig.API_KEY.isEmpty()) {
            assertNull(request.header("X-API-Key"))
        } else {
            assertEquals(BuildConfig.API_KEY, request.header("X-API-Key"))
        }
    }

    @Test
    fun theDeviceIdIsReadFreshSoAChangedAndroidIdIsSentOnTheNextRequest() {
        ApiClient.init(context)
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "aaaaaaaaaaaaaaaa")
        assertEquals("aaaaaaaaaaaaaaaa", send("decision").header("X-Device-ID"))

        // Android gives a new ANDROID_ID after a factory reset or a new signing key.
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "bbbbbbbbbbbbbbbb")
        assertEquals("bbbbbbbbbbbbbbbb", send("decision").header("X-Device-ID"))
    }

    // --- Body field names, as the server reads them -----------------------------------------

    private fun keys(payload: Any): Set<String> = json(payload).keySet()

    private fun json(payload: Any): JsonObject = JsonParser.parseString(gson.toJson(payload)).asJsonObject

    @Test
    fun decisionBodyHasExactlyTheServersFields() {
        val payload = DecisionPayload("c1", 7, "dev", "SOCIAL", 300, true, 4, 1_700_000_000_000)
        assertEquals(
            setOf("context_id", "task_id", "device_id", "app_type", "continuous_duration",
                "focused_task", "switch_count", "timestamp"),
            keys(payload)
        )
    }

    @Test
    fun rewardBodyHasExactlyTheServersFieldsAndSendsAnUnknownNotificationAsNull() {
        val payload = RewardPayload("dev", "c1", 7, true, false, 300, null, 1_700_000_000_000, true)
        val body = json(payload)
        assertEquals(
            setOf("device_id", "context_id", "task_id", "screen_locked", "app_closed",
                "time_to_close", "notification_shown", "window_started_at", "window_recovered"),
            body.keySet()
        )
        // The server requires the field even when the phone doesn't know: null, not missing.
        assertTrue(body.get("notification_shown").isJsonNull)
    }

    @Test
    fun consentAndDeleteBodiesHaveExactlyTheServersFields() {
        assertEquals(
            setOf("device_id", "consented", "consent_time_utc"),
            keys(ConsentPayload("dev", true, "2026-12-12T09:00:00Z"))
        )
        assertEquals(setOf("device_id"), keys(DeleteParticipantPayload("dev")))
    }

    @Test
    fun syncObservationHasTheServersFieldsAtEveryLevel() {
        val observation = ObservationPayload(
            contextId = "c1", taskId = 7, appType = "SOCIAL", continuousDuration = 300,
            focusedTask = false, switchCount = 2, timestamp = 1_700_000_000_000,
            decision = DecisionRecord("local", true, 0.4, null, null, 3, null),
            reward = null,
        )
        val bandits = LocalBanditsPayload(
            policyVersion = 3,
            global = LocalBanditPayload(5, listOf(listOf(1.0)), listOf(0.0)),
            participant = null,
        )
        val body = json(BanditSyncPayload("dev", listOf(observation), bandits))

        assertEquals(setOf("device_id", "observations", "local_bandits"), body.keySet())
        val obs = body.getAsJsonArray("observations")[0].asJsonObject
        assertEquals(
            setOf("context_id", "task_id", "app_type", "continuous_duration", "focused_task",
                "switch_count", "timestamp", "decision", "reward"),
            obs.keySet()
        )
        assertTrue(obs.get("reward").isJsonNull) // no reward yet: null, not missing
        assertEquals(
            setOf("source", "notify", "probability", "global_version", "participant_version",
                "policy_version", "notification_shown"),
            obs.getAsJsonObject("decision").keySet()
        )
        val local = body.getAsJsonObject("local_bandits")
        // The server reads "global" (a Python keyword, aliased there), not "global_".
        assertEquals(setOf("policy_version", "global", "participant"), local.keySet())
        assertTrue(local.get("participant").isJsonNull)
        assertEquals(setOf("base_version", "precision", "eta"), local.getAsJsonObject("global").keySet())
    }

    @Test
    fun syncRewardHasTheServersFields() {
        val reward = RewardRecord(true, true, 42, 1_700_000_000_000, false)
        assertEquals(
            setOf("screen_locked", "app_closed", "time_to_close", "window_started_at", "window_recovered"),
            keys(reward)
        )
    }

    @Test
    fun integersAreSentAsWholeNumbersSoTheServersStrictIntegersAcceptThem() {
        // The server validates in strict mode: 300.0 for an integer field would be refused.
        val raw = gson.toJson(DecisionPayload("c1", 7, "dev", "SOCIAL", 300, true, 4, 1_700_000_000_123))
        assertTrue(raw, raw.contains("\"continuous_duration\":300,"))
        assertTrue(raw, raw.contains("\"switch_count\":4,"))
        assertTrue(raw, raw.contains("\"task_id\":7,"))
        // Epoch milliseconds keep every digit (no rounding through a double).
        assertTrue(raw, raw.contains("\"timestamp\":1700000000123"))
    }

    @Test
    fun aDecisionAnswerWithoutVersionsStillParses() {
        // The server sends participant_version null for a participant with no bandit yet.
        val answer = gson.fromJson(
            """{"notify":true,"probability":0.9,"global_version":3,"participant_version":null,"policy_version":1}""",
            DecisionResponse::class.java
        )
        assertEquals(true, answer.notify)
        assertEquals(0.9, answer.probability, 0.0)
        assertEquals(3L, answer.globalVersion)
        assertNull(answer.participantVersion)
    }
}
