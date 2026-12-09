package com.pocaille.mediaplayer.background

import kotlin.math.roundToLong

/**
 * Frames of the looping video as ExoPlayer schedules them (PLAN.md T8): one call per frame about to be shown,
 * with its time in the file and its release time on screen. A release gap of n frame periods means n - 1
 * frames lost; when the time in the file goes back, the loop seam was crossed and the gap is counted for it.
 * Frame period: the last positive step of the file time (30 fps file = 33.3 ms, even on a 60 Hz screen).
 * onFrame returns an Event for each seam and each loss (the caller logs them).
 * Called on the ExoPlayer playback thread, read on the UI thread: synchronized. Pure logic: unit tested.
 */
class VideoFrameCounter {
    data class Event(val seam: Boolean, val index: Int, val gapMs: Double, val lost: Long)
    data class Snapshot(val frames: Long, val lost: Long, val maxGapMs: Double, val seams: Int, val seamLost: Long,
                        val fps: Double?, val periodMs: Double?)

    private var frames = 0L
    private var lost = 0L
    private var maxGapNs = 0L
    private var seams = 0
    private var seamLost = 0L
    private var lastPtsUs = -1L
    private var lastReleaseNs = 0L
    private var periodUs = 0L
    private val recent = ArrayDeque<Long>()      // release times of the last FPS_WINDOW frames

    @Synchronized
    fun reset() {
        frames = 0; lost = 0; maxGapNs = 0; seams = 0; seamLost = 0; lastPtsUs = -1; recent.clear()
    }

    /** The seam just crossed, or a loss elsewhere; null for a normal frame. */
    @Synchronized
    fun onFrame(ptsUs: Long, releaseNs: Long): Event? {
        var event: Event? = null
        if (lastPtsUs >= 0) {
            val step = ptsUs - lastPtsUs
            if (step in 1 until MAX_PERIOD_US) periodUs = step
            val gap = releaseNs - lastReleaseNs
            val n = if (periodUs > 0 && gap > 0) (gap / (periodUs * 1000.0)).roundToLong() - 1 else 0L
            val missed = n.coerceAtLeast(0L)
            lost += missed
            if (gap > maxGapNs) maxGapNs = gap
            if (step < 0) {
                seams++; seamLost += missed
                event = Event(true, seams, gap / 1e6, missed)
            } else if (missed > 0) event = Event(false, seams, gap / 1e6, missed)
        }
        frames++
        lastPtsUs = ptsUs; lastReleaseNs = releaseNs
        recent.addLast(releaseNs)
        while (recent.size > FPS_WINDOW) recent.removeFirst()
        return event
    }

    @get:Synchronized
    val snapshot: Snapshot get() {
        val fps = if (recent.size >= 2) (recent.size - 1) * 1e9 / (recent.last() - recent.first()).coerceAtLeast(1) else null
        return Snapshot(frames, lost, maxGapNs / 1e6, seams, seamLost, fps, if (periodUs > 0) periodUs / 1000.0 else null)
    }

    companion object {
        const val FPS_WINDOW = 61
        /** A file time step above this is a seek, not a frame period. */
        const val MAX_PERIOD_US = 200_000L
    }
}
