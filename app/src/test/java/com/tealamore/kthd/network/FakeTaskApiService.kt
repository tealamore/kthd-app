package com.tealamore.kthd.network

import com.tealamore.kthd.bandit.Bandits
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.HttpException
import retrofit2.Response

/** Base fake: every endpoint fails unless a test overrides it. */
open class FakeTaskApiService : TaskApiService {
    val errorReports = mutableListOf<ErrorReportPayload>()

    override suspend fun requestDecision(payload: DecisionPayload, idempotencyKey: String): DecisionResponse =
        throw UnsupportedOperationException("requestDecision not stubbed")

    override suspend fun syncBandits(payload: BanditSyncPayload, idempotencyKey: String): Bandits =
        throw UnsupportedOperationException("syncBandits not stubbed")

    override suspend fun sendConsent(payload: ConsentPayload, idempotencyKey: String): ConsentResponse =
        throw UnsupportedOperationException("sendConsent not stubbed")

    override suspend fun sendReward(payload: RewardPayload, idempotencyKey: String): RewardResponse =
        throw UnsupportedOperationException("sendReward not stubbed")

    override suspend fun deleteParticipantData(payload: DeleteParticipantPayload, idempotencyKey: String): DeleteParticipantResponse =
        throw UnsupportedOperationException("deleteParticipantData not stubbed")

    override suspend fun sendTask(payload: TaskPayload, idempotencyKey: String): TaskResponse =
        throw UnsupportedOperationException("sendTask not stubbed")

    /** Accepts error reports by default and records them. */
    override suspend fun reportError(payload: ErrorReportPayload, idempotencyKey: String): ErrorReportResponse {
        errorReports += payload
        return ErrorReportResponse(success = true)
    }
}

/** The exception Retrofit throws for a non-2xx response. */
fun httpError(code: Int, body: String = "error $code"): HttpException =
    HttpException(Response.error<Any>(code, body.toResponseBody("application/json".toMediaType())))
