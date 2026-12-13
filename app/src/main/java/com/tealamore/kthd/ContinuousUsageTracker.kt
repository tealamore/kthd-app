package com.tealamore.kthd

import com.tealamore.kthd.data.Observation

/**
 * Tracks how long one app has been used continuously, for the intervention trigger.
 *
 * A run of one app survives interruptions of up to [maxGapMs]: other apps opening briefly,
 * the screen turning off or locking, or the app pausing and resuming as it moves between its
 * own screens. A run ends when the app is away for longer than that, and a new run starts.
 *
 * A break is measured from when the app left to when it came back, whatever happened in
 * between: Instagram → launcher → Messages → launcher → Instagram in 6 seconds is one
 * 6-second break, and the Instagram run carries on. (Study design decision, December 2026:
 * any break of 10 seconds or less counts as a break, however many apps it passes through.)
 *
 * The first decision comes after [thresholdMs] (5 minutes) of a run. If the run goes on, the
 * next one comes [thresholdMs] after the previous decision's reward window closes: the window
 * lasts [rewardWindowMs] (5 minutes) from the decision, so in one long run of Instagram the
 * bandit is asked at about 5, 15, 25, 35 minutes and so on. Windows never overlap, and each
 * decision's continuous_duration tells the bandit how long the run has lasted. A run that ends
 * (a break longer than [maxGapMs]) starts the count again from zero. (Study design decision,
 * December 13, 2026: "5 minutes after the previous decision-reward window closes".)
 *
 * Runs of KTHD itself and of [ignoredPackages] (the phone's home screen apps) never trigger:
 * sitting on the home screen isn't using an app. They still count as other apps, so 10 seconds
 * on the home screen ends an Instagram run as before. (Study design decision, December 13, 2026.)
 *
 * The run lives only in memory, so if Android kills and restarts the service, the next run
 * starts counting from the restart.
 *
 * Fed with Android usage events (in time order) plus [interrupted] when the service sees the
 * screen off or locked. Plain Kotlin, no Android types, so it can be unit tested.
 */
class ContinuousUsageTracker(
    private val ownPackage: String,
    private val thresholdMs: Long = THRESHOLD_MS,
    private val maxGapMs: Long = MAX_GAP_MS,
    private val rewardWindowMs: Long = REWARD_WINDOW_MS,
    private val ignoredPackages: Set<String> = emptySet(),
) {
    /** One app's run. [nextTriggerMs] is when the bandit should next be asked about it. */
    private class Run(val pkg: String, val startMs: Long, var nextTriggerMs: Long)

    private class Left(val run: Run, val atMs: Long)

    private var run: Run? = null
    /** When the current run's app stopped being in front, or null while it's in front. */
    private var awaySince: Long? = null
    /** Runs of apps left within the last [maxGapMs], by package, kept so they can resume. */
    private val recent = HashMap<String, Left>()

    /** Times a different app came to the front (screens inside one app don't count). */
    var switchCount = 0
        private set

    /** The app of the current run while it's in front, else null. */
    val activePackage: String? get() = run?.takeIf { awaySince == null }?.pkg

    fun onResumed(pkg: String, atMs: Long) {
        val current = run
        if (current != null && current.pkg == pkg) {
            val away = awaySince
            if (away != null && atMs - away > maxGapMs) startRun(pkg, atMs)
            awaySince = null
            return
        }
        if (current != null) recent[current.pkg] = Left(current, awaySince ?: atMs)
        recent.values.removeAll { atMs - it.atMs > maxGapMs }
        val back = recent.remove(pkg)
        if (back != null) {
            // Back to an app left within the gap: its run carries on.
            run = back.run
            awaySince = null
        } else {
            startRun(pkg, atMs)
        }
        switchCount++
    }

    fun onPaused(pkg: String, atMs: Long) {
        if (run?.pkg == pkg && awaySince == null) awaySince = atMs
    }

    /** The screen is off or locked: the current app is no longer in front. */
    fun interrupted(atMs: Long) {
        if (run != null && awaySince == null) awaySince = atMs
    }

    /** Seconds the current run has lasted, or null if no app's run is in front. */
    fun continuousSeconds(nowMs: Long): Long? =
        run?.takeIf { awaySince == null }?.let { (nowMs - it.startMs) / 1000 }

    /**
     * The app to ask the bandit about now, or null: in front, not this app or a home screen
     * app, and its run has
     * reached its next decision time (see the class comment). A decision moves that time to
     * [thresholdMs] after its reward window closes, so each decision is returned once.
     */
    fun checkTrigger(nowMs: Long): String? {
        val current = run ?: return null
        if (awaySince != null || current.pkg == ownPackage || current.pkg in ignoredPackages) return null
        if (nowMs < current.nextTriggerMs) return null
        current.nextTriggerMs = nowMs + rewardWindowMs + thresholdMs
        return current.pkg
    }

    private fun startRun(pkg: String, atMs: Long) {
        run = Run(pkg, atMs, nextTriggerMs = atMs + thresholdMs)
        awaySince = null
    }

    companion object {
        /** Continuous use of one app (other than KTHD) before the bandit is asked: 5 minutes. */
        const val THRESHOLD_MS = 5 * 60 * 1000L
        /** Longest interruption that doesn't end a run: 10 seconds. */
        const val MAX_GAP_MS = 10 * 1000L
        /** How long a decision's reward window lasts: 5 minutes ([Observation.REWARD_WINDOW_MS]). */
        const val REWARD_WINDOW_MS = Observation.REWARD_WINDOW_MS
    }
}
