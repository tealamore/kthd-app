package com.tealamore.kthd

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
 * Fed with Android usage events (in time order) plus [interrupted] when the service sees the
 * screen off or locked. Plain Kotlin, no Android types, so it can be unit tested.
 */
class ContinuousUsageTracker(
    private val ownPackage: String,
    private val thresholdMs: Long = THRESHOLD_MS,
    private val maxGapMs: Long = MAX_GAP_MS,
) {
    private class Run(val pkg: String, val startMs: Long, var triggered: Boolean = false)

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
     * The app to trigger for, once per run: in front, not this app, and used continuously
     * for at least the threshold. Marks the run as triggered.
     */
    fun checkTrigger(nowMs: Long): String? {
        val current = run ?: return null
        if (awaySince != null || current.triggered || current.pkg == ownPackage) return null
        if (nowMs - current.startMs < thresholdMs) return null
        current.triggered = true
        return current.pkg
    }

    private fun startRun(pkg: String, atMs: Long) {
        run = Run(pkg, atMs)
        awaySince = null
    }

    companion object {
        /** Continuous use of one app (other than KTHD) before the bandit is asked: 5 minutes. */
        const val THRESHOLD_MS = 5 * 60 * 1000L
        /** Longest interruption that doesn't end a run: 10 seconds. */
        const val MAX_GAP_MS = 10 * 1000L
    }
}
