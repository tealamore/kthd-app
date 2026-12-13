package com.tealamore.kthd

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.tealamore.kthd.bandit.AppCategory
import com.tealamore.kthd.bandit.SystemUsageEventSource
import com.tealamore.kthd.bandit.UsageEventRecord
import com.tealamore.kthd.bandit.UsageEventSource
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.Task
import com.tealamore.kthd.network.ApiClient
import com.tealamore.kthd.network.RequestSyncManager
import com.tealamore.kthd.network.TaskPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sends a record of each completed task to the backend (`POST /task`, queued): its name as the
 * participant typed it, whether it was a focused task, when it started and ended, and how long
 * each app category was in the foreground during it. See CONTRACT.md, *Record a Completed Task*.
 */
object TaskRecord {
    /** The backend accepts names up to this length; longer ones are cut. */
    const val MAX_NAME_LENGTH = 500

    // UsageEvents.Event types. Plain values so they compile against older API levels.
    private const val ACTIVITY_RESUMED = 1 // MOVE_TO_FOREGROUND before Android 10
    private const val ACTIVITY_PAUSED = 2 // MOVE_TO_BACKGROUND before Android 10
    private const val SCREEN_NON_INTERACTIVE = 16
    private const val KEYGUARD_SHOWN = 17
    private const val DEVICE_SHUTDOWN = 26

    /**
     * Seconds each app category was in the foreground between [start] and [end], from Android's
     * usage history. An app counts from when it comes to the front until it goes to the
     * background, another app comes to the front, the screen turns off or locks, or the phone shuts
     * down. Apps in [ignoredPackages] (KTHD itself and the home screen) are left out, and so are
     * categories with less than a second.
     */
    fun appCategorySeconds(
        events: List<UsageEventRecord>,
        start: Long,
        end: Long,
        ignoredPackages: Set<String>,
        categoryOf: (String) -> String
    ): Map<String, Long> {
        val msByPackage = mutableMapOf<String, Long>()
        var current: String? = null
        var since = start

        fun close(at: Long) {
            val pkg = current ?: return
            if (pkg !in ignoredPackages && at > since) {
                msByPackage[pkg] = (msByPackage[pkg] ?: 0L) + (at - since)
            }
            current = null
        }

        for (event in events.sortedBy { it.timestamp }) {
            if (event.timestamp < start || event.timestamp > end) continue
            when (event.type) {
                ACTIVITY_RESUMED -> {
                    close(event.timestamp)
                    if (event.packageName != null) {
                        current = event.packageName
                        since = event.timestamp
                    }
                }
                ACTIVITY_PAUSED -> if (event.packageName == current) close(event.timestamp)
                SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN -> close(event.timestamp)
            }
        }
        close(end)

        val msByCategory = mutableMapOf<String, Long>()
        for ((pkg, ms) in msByPackage) {
            val category = categoryOf(pkg)
            msByCategory[category] = (msByCategory[category] ?: 0L) + ms
        }
        return msByCategory.mapValues { it.value / 1000 }.filterValues { it > 0 }.toSortedMap()
    }

    /** The task's record as sent to the backend. [task] must be completed. */
    fun payload(deviceId: String, task: Task, appCategorySeconds: Map<String, Long>): TaskPayload {
        val completedAt = requireNotNull(task.completedAt) { "task ${task.id} is not completed" }
        return TaskPayload(
            deviceId = deviceId,
            taskId = task.id,
            taskName = task.label.take(MAX_NAME_LENGTH),
            focusedTask = task.focusedTask,
            startedAt = task.startedAt,
            completedAt = maxOf(completedAt, task.startedAt),
            appCategorySeconds = appCategorySeconds
        )
    }

    /**
     * Queues the record of a completed task. Does nothing without consent, or if [task] isn't
     * completed. Reading the usage history can take a moment, so it runs off the main thread.
     */
    suspend fun report(
        context: Context,
        task: Task,
        db: AppDatabase = AppDatabase.getDatabase(context),
        usageEvents: UsageEventSource = SystemUsageEventSource(context),
        ignoredPackages: Set<String> = defaultIgnoredPackages(context),
        categoryOf: (String) -> String = { categoryOf(context.packageManager, it) },
        triggerSync: Boolean = true
    ) {
        if (!ConsentManager.hasConsented(context)) return
        val completedAt = task.completedAt ?: return
        val categories = withContext(Dispatchers.IO) {
            appCategorySeconds(
                usageEvents.events(task.startedAt, completedAt),
                task.startedAt, completedAt, ignoredPackages, categoryOf
            )
        }
        val payload = payload(ApiClient.getDeviceId(context), task, categories)
        RequestSyncManager.enqueueTask(context, payload, db, triggerSync)
    }

    private fun defaultIgnoredPackages(context: Context): Set<String> =
        TaskForegroundService.homeScreenPackages(context.packageManager) + context.packageName

    /** The app's Android category name (see [AppCategory]), or UNDEFINED if it can't be read. */
    internal fun categoryOf(packageManager: PackageManager, pkg: String): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                AppCategory.name(packageManager.getApplicationInfo(pkg, 0).category)
            } catch (e: Exception) {
                Log.d("TaskRecord", "No category for $pkg: $e")
                AppCategory.UNDEFINED
            }
        } else {
            AppCategory.UNDEFINED
        }
}
