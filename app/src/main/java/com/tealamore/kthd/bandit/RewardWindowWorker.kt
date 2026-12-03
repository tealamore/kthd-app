package com.tealamore.kthd.bandit

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.tealamore.kthd.network.ApiClient
import java.util.concurrent.TimeUnit

/**
 * Runs shortly after a reward window should have ended and finishes it if the live monitor
 * couldn't (the app was killed, or the phone restarted: WorkManager keeps the job across both,
 * and re-schedules it on the next app start after a force stop). Needs no network: a reward that
 * can't be sent is learned locally and synced later.
 */
class RewardWindowWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ApiClient.init(applicationContext)
        RewardWindowRecovery.create(applicationContext).recover()
        return Result.success()
    }

    companion object {
        /** Margin after the window's end, so the live monitor normally finishes it first. */
        private const val GRACE_MS = 30_000L

        fun uniqueWorkName(contextId: String) = "reward_window_$contextId"

        fun schedule(context: Context, contextId: String, windowEndsAt: Long) {
            val delayMs = (windowEndsAt + GRACE_MS - System.currentTimeMillis()).coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<RewardWindowWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            try {
                WorkManager.getInstance(context)
                    .enqueueUniqueWork(uniqueWorkName(contextId), ExistingWorkPolicy.KEEP, request)
            } catch (e: IllegalStateException) {
                // Only happens if WorkManager isn't initialized (e.g. in some unit tests).
                Log.e("RewardWindowWorker", "Could not schedule reward window check", e)
            }
        }
    }
}
