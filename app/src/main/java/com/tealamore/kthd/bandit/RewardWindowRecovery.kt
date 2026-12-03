package com.tealamore.kthd.bandit

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.tealamore.kthd.ConsentManager
import com.tealamore.kthd.data.AppDatabase
import com.tealamore.kthd.data.Observation
import kotlin.math.min

/** One entry from Android's usage history. */
data class UsageEventRecord(val timestamp: Long, val type: Int, val packageName: String?)

fun interface UsageEventSource {
    /** Usage events between [startMs] and [endMs], oldest first. Empty if they can't be read. */
    fun events(startMs: Long, endMs: Long): List<UsageEventRecord>
}

/** Reads Android's usage history (needs the usage access the app already asks for). */
class SystemUsageEventSource(context: Context) : UsageEventSource {
    private val appContext = context.applicationContext

    override fun events(startMs: Long, endMs: Long): List<UsageEventRecord> = try {
        val manager = appContext.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = manager.queryEvents(startMs, endMs)
        val event = UsageEvents.Event()
        buildList {
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                add(UsageEventRecord(event.timeStamp, event.eventType, event.packageName))
            }
        }
    } catch (e: Exception) {
        Log.w("SystemUsageEventSource", "Could not read usage events", e)
        emptyList()
    }
}

/** Reward-window progress: what the reward would be if the window ended now. */
data class WindowProgress(val screenLocked: Boolean, val appClosed: Boolean, val timeToCloseSec: Int)

/**
 * Works out what happened during part of a reward window the app wasn't watching (it was killed,
 * or the phone restarted), from Android's usage history. Mirrors what the live monitor records:
 *
 * - **Screen locked**: the screen turned off, the keyguard was shown, or the phone shut down or
 *   restarted.
 * - **App closed**: another app came to the foreground, the keyguard was shown, or the phone shut
 *   down or restarted. The time to close is counted from the start of the window.
 *
 * Screen and keyguard events exist from Android 9, shutdown/startup events from Android 10. On
 * older versions a restart is still detected from the boot time.
 */
object RewardGapFiller {
    // UsageEvents.Event types. Plain values so they compile against older API levels.
    const val ACTIVITY_RESUMED = 1 // MOVE_TO_FOREGROUND before Android 10
    const val SCREEN_NON_INTERACTIVE = 16
    const val KEYGUARD_SHOWN = 17
    const val DEVICE_SHUTDOWN = 26
    const val DEVICE_STARTUP = 27

    fun fill(
        progress: WindowProgress,
        events: List<UsageEventRecord>,
        targetPackage: String,
        windowStart: Long,
        gapStart: Long,
        gapEnd: Long,
        bootTime: Long
    ): WindowProgress {
        var screenLocked = progress.screenLocked
        var appClosed = progress.appClosed
        var timeToClose = progress.timeToCloseSec

        fun close(at: Long) {
            val sec = ((at - windowStart) / 1000).toInt().coerceIn(0, Observation.REWARD_WINDOW_SEC)
            timeToClose = if (appClosed) min(timeToClose, sec) else sec
            appClosed = true
        }

        for (event in events) {
            if (event.timestamp < gapStart || event.timestamp > gapEnd) continue
            when (event.type) {
                ACTIVITY_RESUMED -> if (event.packageName != null && event.packageName != targetPackage) close(event.timestamp)
                SCREEN_NON_INTERACTIVE -> screenLocked = true
                KEYGUARD_SHOWN, DEVICE_SHUTDOWN, DEVICE_STARTUP -> {
                    screenLocked = true
                    close(event.timestamp)
                }
            }
        }
        // The phone restarted during the gap: it was off, then locked, and the app wasn't open.
        if (bootTime in (gapStart + 1)..gapEnd) {
            screenLocked = true
            close(bootTime)
        }
        return WindowProgress(screenLocked, appClosed, timeToClose)
    }
}

/**
 * Picks reward windows back up after the app was killed or the phone restarted. Each window's
 * progress is stored on its observation; for the time nobody was watching, the progress is filled
 * in from Android's usage history. Windows whose 5 minutes are over are finished (their reward is
 * sent or learned locally); the rest are returned so the live monitor can resume them.
 *
 * Runs when the app starts, when the tracking service starts, and from [RewardWindowWorker] at
 * the end of each window.
 */
class RewardWindowRecovery(
    context: Context,
    private val bandit: ResilientBandit,
    private val db: AppDatabase,
    private val usageEvents: UsageEventSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val bootTime: () -> Long = { System.currentTimeMillis() - SystemClock.elapsedRealtime() }
) {
    private val appContext = context.applicationContext

    /** Returns the observations whose reward window is still running, with their latest progress. */
    suspend fun recover(): List<Observation> {
        if (!ConsentManager.hasConsented(appContext)) return emptyList()
        val now = clock()
        val running = mutableListOf<Observation>()
        for (observation in db.observationDao().getAwaitingReward()) {
            val gapEnd = min(now, observation.windowEndsAt)
            if (gapEnd > observation.windowCheckedAt) {
                val filled = RewardGapFiller.fill(
                    progress = WindowProgress(observation.windowScreenLocked, observation.windowAppClosed, observation.windowTimeToClose),
                    events = usageEvents.events(observation.windowCheckedAt, gapEnd),
                    targetPackage = observation.targetPackage,
                    windowStart = observation.windowStartedAt,
                    gapStart = observation.windowCheckedAt,
                    gapEnd = gapEnd,
                    bootTime = bootTime()
                )
                bandit.recordWindowProgress(
                    observation.contextId, filled.screenLocked, filled.appClosed, filled.timeToCloseSec, gapEnd,
                    // Short gaps are just the live monitor's save interval, not missed time.
                    recovered = gapEnd - observation.windowCheckedAt > LIVE_MONITOR_LAG_MS
                )
            }
            if (now >= observation.windowEndsAt) {
                bandit.finishRewardWindow(observation.contextId)
            } else {
                db.observationDao().get(observation.contextId)?.let { running += it }
            }
        }
        return running
    }

    companion object {
        /** The live monitor saves every 15 s, vouching for progress up to its last 20 s poll. */
        const val LIVE_MONITOR_LAG_MS = 60_000L

        fun create(context: Context): RewardWindowRecovery = RewardWindowRecovery(
            context,
            ResilientBandit.get(context),
            AppDatabase.getDatabase(context),
            SystemUsageEventSource(context)
        )
    }
}
