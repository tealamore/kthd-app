package com.tealamore.kthd

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.tealamore.kthd.bandit.AppCategory
import com.tealamore.kthd.bandit.ContextInput
import com.tealamore.kthd.bandit.ResilientBandit
import com.tealamore.kthd.bandit.RewardWindowRecovery
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.ObservationStatus
import com.tealamore.kthd.data.Task
import com.tealamore.kthd.network.ApiClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TaskForegroundService : Service() {

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.Default + serviceJob)
    private var pollingJob: Job? = null
    private var lastPollTime = System.currentTimeMillis()
    private var currentForegroundPackage: String? = null
    private val usageTracker by lazy {
        ContinuousUsageTracker(ownPackage = packageName, ignoredPackages = homeScreenPackages(packageManager))
    }
    private var currentTaskId: Long = NO_TASK

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val taskLabel = intent?.getStringExtra(EXTRA_TASK_LABEL) ?: "Active Task"
        val intentTaskId = intent?.getLongExtra(EXTRA_TASK_ID, NO_TASK) ?: NO_TASK
        createNotificationChannel()
        val notification = createNotification(taskLabel)
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID, 
                notification, 
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        // Never collect data without consent (e.g. a sticky restart after the participant
        // deleted their data). startForeground must still be called first to avoid a crash.
        if (!ConsentManager.hasConsented(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        resumeRewardWindows()

        if (intentTaskId != NO_TASK) {
            currentTaskId = intentTaskId
            startTracking(taskLabel)
        } else {
            // A sticky restart: Android re-created the service without the intent that named
            // the task. Pick up the task that is still active, or stop if there is none, so
            // nothing is tracked outside a task or logged without one.
            serviceScope.launch {
                val active = try {
                    activeTaskLookup(applicationContext)
                } catch (e: Exception) {
                    Log.e("TaskForegroundService", "Couldn't look up the active task after a restart", e)
                    null
                }
                withContext(Dispatchers.Main) {
                    if (active == null) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        currentTaskId = active.id
                        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                            .notify(NOTIFICATION_ID, createNotification(active.label))
                        startTracking(active.label)
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun startTracking(taskLabel: String) {
        if (pollingJob == null || pollingJob?.isCompleted == true) {
            startPolling(taskLabel)
        }
    }

    /** The task this service is tracking, or [NO_TASK] before one is known. */
    @VisibleForTesting
    internal val trackedTaskId: Long get() = currentTaskId

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        serviceJob.cancel()
    }

    private fun startPolling(taskLabel: String) {
        pollingJob = serviceScope.launch {
            while (true) {
                pollUsageEvents(taskLabel)
                delay(20.seconds) // Poll every 20 seconds
            }
        }
    }

    private fun pollUsageEvents(taskLabel: String) {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        val keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        
        val isScreenOn = powerManager.isInteractive
        val isLocked = keyguardManager.isDeviceLocked

        if (isLocked) {
            currentForegroundPackage = null
            // Events up to now carry the exact time the app left the screen.
            feedUsageEvents(lastPollTime, System.currentTimeMillis(), updateForeground = false)
            usageTracker.interrupted(System.currentTimeMillis())
            lastPollTime = System.currentTimeMillis()
            return
        }

        if (!isScreenOn) {
            // Effectively pause polling - don't process events, just keep lastPollTime current
            feedUsageEvents(lastPollTime, System.currentTimeMillis(), updateForeground = false)
            usageTracker.interrupted(System.currentTimeMillis())
            lastPollTime = System.currentTimeMillis()
            return
        }

        val endTime = System.currentTimeMillis()
        feedUsageEvents(lastPollTime, endTime, updateForeground = true)

        // Trigger after 5 minutes of continuous use of one app, allowing gaps of up to
        // 10 seconds, then again 5 minutes after each reward window closes while the run
        // goes on (ContinuousUsageTracker).
        val now = System.currentTimeMillis()
        usageTracker.checkTrigger(now)?.let { pkg ->
            triggerThresholdAction(pkg, usageTracker.continuousSeconds(now) ?: 0)
        }

        usageTracker.activePackage?.let { activePkg ->
            Log.d("TaskForegroundService", "Current app: $activePkg, Continuous duration: ${usageTracker.continuousSeconds(now) ?: 0}s")
        }
        
        lastPollTime = endTime
    }

    /**
     * Feeds Android's usage events between [fromMs] and [toMs] to the continuous-use tracker.
     * With [updateForeground], also keeps [currentForegroundPackage] (used by the reward window)
     * up to date, as before.
     */
    private fun feedUsageEvents(fromMs: Long, toMs: Long, updateForeground: Boolean) {
        val usageStatsManager = getSystemService(USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usageStatsManager.queryEvents(fromMs, toMs)
        val event = UsageEvents.Event()

        val resumeEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            UsageEvents.Event.ACTIVITY_RESUMED
        } else {
            @Suppress("DEPRECATION")
            UsageEvents.Event.MOVE_TO_FOREGROUND
        }

        val pauseEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            UsageEvents.Event.ACTIVITY_PAUSED
        } else {
            @Suppress("DEPRECATION")
            UsageEvents.Event.MOVE_TO_BACKGROUND
        }

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == resumeEvent) {
                if (updateForeground) currentForegroundPackage = event.packageName
                usageTracker.onResumed(event.packageName, event.timeStamp)
            } else if (event.eventType == pauseEvent) {
                if (updateForeground && event.packageName == currentForegroundPackage) {
                    // App went to background (or is moving between its own screens)
                    currentForegroundPackage = null
                }
                usageTracker.onPaused(event.packageName, event.timeStamp)
            }
        }
    }

    private fun triggerThresholdAction(pkg: String, durationSec: Long) {
        // The category title is shown to the participant; the stable category name is the
        // model feature sent to the backend.
        var appType = AppCategory.UNDEFINED
        val appName = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val info = packageManager.getApplicationInfo(pkg, 0)
                appType = AppCategory.name(info.category)
                ApplicationInfo.getCategoryTitle(this, info.category)?.toString() ?: pkg
            } else {
                pkg
            }
        } catch (e: Exception) {
            Log.d("TaskForegroundService", "exception thrown: $e")
            pkg
        }

        Log.d("TaskForegroundService", "Continuous use threshold hit for $appName ($pkg, $appType)")

        val taskId = currentTaskId
        // No decision without a task to attach it to (the task is looked up after a restart).
        if (taskId == NO_TASK) return
        val switchCount = usageTracker.switchCount
        serviceScope.launch {
            if (!ConsentManager.hasConsented(applicationContext)) return@launch

            ApiClient.init(applicationContext)
            val focusedTask = AppDatabase.getDatabase(applicationContext).taskDao().getTaskById(taskId)?.focusedTask ?: false
            val decision = ResilientBandit.get(applicationContext).decide(
                ContextInput(
                    taskId = taskId,
                    targetPackage = pkg,
                    appType = appType,
                    continuousDuration = durationSec,
                    focusedTask = focusedTask,
                    switchCount = switchCount
                )
            ) ?: return@launch

            val shown = decision.notify && showCheckInNotification()
            ResilientBandit.get(applicationContext).recordNotificationShown(decision.contextId, shown)
            // The reward is observed whether or not the participant was notified.
            startRewardMonitoring(decision.contextId)
        }
    }

    /**
     * Picks up reward windows interrupted by the app being killed or the phone restarting, and
     * finishes those that are over. Ones still running aren't watched live again: right after a
     * restart the service doesn't know the foreground app yet, so it would wrongly count the app
     * as closed. [com.tealamore.kthd.bandit.RewardWindowWorker] finishes them from the usage
     * history when their 5 minutes are up.
     */
    private fun resumeRewardWindows() {
        serviceScope.launch {
            ApiClient.init(applicationContext)
            RewardWindowRecovery.create(applicationContext).recover()
        }
    }

    /**
     * Watches a new context's 5-minute reward window live, saving progress as it goes so the
     * window can be picked up again if the app dies (see [RewardWindowRecovery]).
     */
    private fun startRewardMonitoring(contextId: String) {
        serviceScope.launch { monitorRewardWindow(contextId) }
    }

    private suspend fun monitorRewardWindow(contextId: String) {
        val bandit = ResilientBandit.get(applicationContext)
        val observation = AppDatabase.getDatabase(applicationContext).observationDao().get(contextId) ?: return
        if (observation.status != ObservationStatus.AWAITING_REWARD) return

        val targetPackage = observation.targetPackage
        val startTime = observation.windowStartedAt
        val pollIntervalMs = 1000L

        var screenLockedEver = observation.windowScreenLocked
        var appClosedEver = observation.windowAppClosed
        var timeToCloseSec = observation.windowTimeToClose
        var lastSavedAt = 0L

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        val keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager

        while (System.currentTimeMillis() < observation.windowEndsAt) {
            val now = System.currentTimeMillis()

            val isScreenOff = !powerManager.isInteractive
            val isLocked = keyguardManager.isDeviceLocked

            val state = RewardEvaluator.evaluate(
                targetPackage = targetPackage,
                currentForegroundPackage = currentForegroundPackage,
                isScreenOff = isScreenOff,
                isLocked = isLocked,
                startTimeMs = startTime,
                nowMs = now,
                previousScreenLockedEver = screenLockedEver,
                previousAppClosedEver = appClosedEver,
                previousTimeToCloseSec = timeToCloseSec
            )

            val changed = state.screenLocked != screenLockedEver || state.appClosed != appClosedEver
            screenLockedEver = state.screenLocked
            appClosedEver = state.appClosed
            timeToCloseSec = state.timeToCloseSec

            // The foreground app is only refreshed by the 20 s usage poll, so progress is
            // only vouched for up to the last poll; recovery fills in anything after it.
            if (changed || now - lastSavedAt >= PROGRESS_SAVE_INTERVAL_MS) {
                bandit.recordWindowProgress(contextId, screenLockedEver, appClosedEver, timeToCloseSec, minOf(now, lastPollTime))
                lastSavedAt = now
            }

            delay(pollIntervalMs.milliseconds)
        }

        bandit.recordWindowProgress(contextId, screenLockedEver, appClosedEver, timeToCloseSec, minOf(observation.windowEndsAt, lastPollTime))
        bandit.finishRewardWindow(contextId)
    }

    /**
     * Shows the intervention notification the bandit decided on. The text is the same every
     * time and never names the app, so the notification is one consistent treatment and doesn't
     * feel like the participant is being watched. Returns whether Android will actually display
     * it (false if the participant turned off notifications or the check-in channel), which is
     * logged with the decision for the study.
     */
    private fun showCheckInNotification(): Boolean {
        val notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        createAlertChannel()

        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(CHECK_IN_TITLE)
            .setContentText(CHECK_IN_TEXT)
            .setStyle(NotificationCompat.BigTextStyle().bigText(CHECK_IN_TEXT))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()

        val enabled = NotificationManagerCompat.from(this).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                notificationManager.getNotificationChannel(ALERT_CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE)
        if (!enabled) return false
        notificationManager.notify(ALERT_NOTIFICATION_ID, notification)
        return true
    }

    private fun createAlertChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                ALERT_CHANNEL_ID,
                "Check-ins",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "An occasional gentle check-in during a work session"
            }
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Work session",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows while a work session is active"
            }
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(taskLabel: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(taskLabel)
            .setContentText(SESSION_TEXT)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .build()
    }

    /**
     * What tapping either notification does: opens KTHD the way its home screen icon does. If
     * the app is already open in the background it comes back as it was; otherwise it starts
     * fresh, and the home screen goes straight to the active task.
     */
    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return PendingIntent.getActivity(
            this, OPEN_APP_REQUEST_CODE, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val ALERT_NOTIFICATION_ID = 1002
        private const val OPEN_APP_REQUEST_CODE = 0
        private const val CHANNEL_ID = "active_task_channel"
        private const val ALERT_CHANNEL_ID = "threshold_alert_channel"
        private const val SESSION_TEXT = "Work session active"
        private const val CHECK_IN_TITLE = "Quick check-in"
        private const val CHECK_IN_TEXT =
            "You've been here a little while. Is this still what you want to be doing?"
        private const val EXTRA_TASK_LABEL = "extra_task_label"
        private const val EXTRA_TASK_ID = "extra_task_id"
        private const val ACTION_STOP = "action_stop"
        private const val PROGRESS_SAVE_INTERVAL_MS = 15_000L
        /** No task known: the intent didn't name one, or a restart hasn't looked it up yet. */
        const val NO_TASK = -1L

        /** Finds the participant's active task after a sticky restart. Replaced in tests. */
        @VisibleForTesting
        internal var activeTaskLookup: suspend (Context) -> Task? = { context ->
            AppDatabase.getDatabase(context).taskDao().getActiveTask()
        }

        /**
         * The phone's home screen apps (launchers), whose runs never trigger a decision.
         * Activities registered for the home screen with a negative priority are left out:
         * on many phones Settings registers one as a fallback while the phone starts up, and
         * Settings is a real app.
         */
        internal fun homeScreenPackages(packageManager: PackageManager): Set<String> {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val launchers = try {
                packageManager.queryIntentActivities(home, PackageManager.MATCH_ALL)
                    .filter { it.priority >= 0 }
                    .mapNotNull { it.activityInfo?.packageName }
                    .toMutableSet()
            } catch (e: Exception) {
                Log.e("TaskForegroundService", "Couldn't list home screen apps", e)
                mutableSetOf()
            }
            // The participant's chosen launcher, unless none is chosen yet ("android" is the
            // system's chooser).
            packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
                ?.takeIf { it != "android" }
                ?.let { launchers += it }
            return launchers
        }

        fun startService(context: Context, taskLabel: String, taskId: Long) {
            val intent = Intent(context, TaskForegroundService::class.java).apply {
                putExtra(EXTRA_TASK_LABEL, taskLabel)
                putExtra(EXTRA_TASK_ID, taskId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, TaskForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
