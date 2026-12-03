package com.tealamore.kthd.bandit

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import androidx.work.WorkerParameters
import com.tealamore.kthd.network.ApiClient
import java.util.concurrent.TimeUnit

/**
 * Syncs pending observations once the device is back online, retrying with exponential backoff
 * until the backend accepts them, including after the app process is killed.
 */
class BanditSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ApiClient.init(applicationContext)
        return if (ResilientBandit.get(applicationContext).syncFinished()) Result.success() else Result.retry()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "bandit_sync"

        /** A no-op if a background sync is already scheduled. */
        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<BanditSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
                .build()
            try {
                WorkManager.getInstance(context)
                    .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
            } catch (e: IllegalStateException) {
                // Only happens if WorkManager isn't initialized (e.g. in some unit tests).
                Log.e("BanditSyncWorker", "Could not schedule background bandit sync", e)
            }
        }
    }
}
