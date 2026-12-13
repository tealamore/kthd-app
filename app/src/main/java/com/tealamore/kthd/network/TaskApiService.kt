package com.tealamore.kthd.network

import android.content.Context
import android.provider.Settings
import com.google.gson.GsonBuilder
import com.tealamore.kthd.BuildConfig
import com.tealamore.kthd.bandit.Bandits
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

/**
 * Every call carries an `Idempotency-Key` header that stays the same across retries of the same
 * request, so the backend can recognise and skip duplicates.
 */
interface TaskApiService {
    @POST("decision")
    suspend fun requestDecision(
        @Body payload: DecisionPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): DecisionResponse

    @POST("bandit/sync")
    suspend fun syncBandits(
        @Body payload: BanditSyncPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): Bandits

    @POST("consent")
    suspend fun sendConsent(
        @Body payload: ConsentPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): ConsentResponse

    @POST("reward")
    suspend fun sendReward(
        @Body payload: RewardPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): RewardResponse

    @POST("participant/delete")
    suspend fun deleteParticipantData(
        @Body payload: DeleteParticipantPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): DeleteParticipantResponse

    @POST("task")
    suspend fun sendTask(
        @Body payload: TaskPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): TaskResponse

    @POST("error")
    suspend fun reportError(
        @Body payload: ErrorReportPayload,
        @Header(IDEMPOTENCY_KEY_HEADER) idempotencyKey: String
    ): ErrorReportResponse

    companion object {
        const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"
    }
}

object ApiClient {
    /** Set with `kthd.apiBaseUrl` in local.properties (see app/build.gradle.kts). */
    private val BASE_URL = BuildConfig.API_BASE_URL

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun getDeviceId(context: Context): String {
        return Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
    }

    private val deviceIdInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
        appContext?.let { ctx ->
            builder.header("X-Device-ID", getDeviceId(ctx))
        }
        // Shared secret the server checks when JITAI_API_KEY is set (CONTRACT.md).
        if (BuildConfig.API_KEY.isNotEmpty()) {
            builder.header("X-API-Key", BuildConfig.API_KEY)
        }
        chain.proceed(builder.build())
    }

    private val logging = HttpLoggingInterceptor().apply {
        // Full request bodies (device ID, study data, API key header) only in debug builds.
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
        redactHeader("X-API-Key")
    }

    private val client = OkHttpClient.Builder()
        .addInterceptor(deviceIdInterceptor)
        .addInterceptor(logging)
        .build()

    /** Nulls are sent explicitly: the contract marks fields like `reward: null` as required. */
    val gson = GsonBuilder().serializeNulls().create()

    val service: TaskApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .client(client)
            .build()
            .create(TaskApiService::class.java)
    }
}
