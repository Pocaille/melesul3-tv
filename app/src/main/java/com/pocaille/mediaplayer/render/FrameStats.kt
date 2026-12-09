package com.pocaille.mediaplayer.render

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Interval between frames, measured on the GL thread right after each onDrawFrame (GLSurfaceView waits
 * for the vsync on swap, so the interval is the one seen on screen). Two views of the same frames:
 *  - windows of 60 frames (PLAN.md 4.3), handed to AdaptiveResolution;
 *  - a longer period (5 s) only for the log.
 * A frame drawn during a fade through black is ignored (onFrame(now, ignored = true)): T2 loses 2 to 3
 * frames per fade, they must not push the resolution down.
 * Missed frames = vsyncs that got no new frame: round(time of the window / target interval) - frames drawn
 * (target: one vsync at 60 fps, two at 30 fps). Not "intervals longer than 25 ms": with Android's buffer
 * queue a shader of 20 ms per frame gives intervals of 20 ms, never 25, while 1 vsync out of 6 shows the
 * same frame again (measured on the box, TESTS.md T3).
 * Writes: GL thread. `snapshot` is read by the UI thread (debug view).
 */
class FrameStats(private val windowFrames: Int = WINDOW_FRAMES) {
    data class Window(val frames: Int, val meanMs: Double, val maxMs: Double, val missed: Int, val seconds: Double) {
        /** Share of the vsyncs of the window that got no new frame (0 to 100). */
        val missedPct get() = if (frames + missed == 0) 0.0 else 100.0 * missed / (frames + missed)
        val fps get() = if (meanMs <= 0.0) 0.0 else 1000.0 / meanMs
        override fun toString() = "%d frames in %.1f s, mean %.2f ms (%.1f fps), max %.1f ms, missed %d (%.1f%%)"
            .format(Locale.ROOT, frames, seconds, meanMs, fps, maxMs, missed, missedPct)
    }

    /** What the debug view shows: last full window, step drawn, frame rate aimed at, missed frames so far (full windows). */
    data class Snapshot(val window: Window?, val step: String, val halfRate: Boolean, val missed: Long, val frames: Long, val ignored: Long) {
        val missedPct get() = if (frames + missed == 0L) 0.0 else 100.0 * missed / (frames + missed)
    }

    private class Acc {
        var count = 0; var sumNs = 0L; var maxNs = 0L
        fun add(d: Long) { count++; sumNs += d; if (d > maxNs) maxNs = d }
        fun clear() { count = 0; sumNs = 0L; maxNs = 0L }
        fun missed(targetNs: Long) = ((sumNs.toDouble() / targetNs).roundToLong() - count).coerceAtLeast(0L).toInt()
        fun window(targetNs: Long) = Window(count, if (count == 0) 0.0 else sumNs / 1e6 / count, maxNs / 1e6, missed(targetNs), sumNs / 1e9)
    }

    private var last = 0L
    private val win = Acc()
    private val period = Acc()
    private var totalFrames = 0L
    private var totalMissed = 0L
    private var totalIgnored = 0L
    private var lastWindow: Window? = null
    private var step = ""

    /** Interval aimed at: one vsync (60 fps) or two (30 fps, one frame out of two). */
    @Volatile var halfRate = false
        set(v) { if (v != field) { field = v; reset() } }

    @Volatile var snapshot = Snapshot(null, "", false, 0, 0, 0)
        private set

    val targetNs get() = if (halfRate) 2 * VSYNC_NS else VSYNC_NS

    /** Forget the current window and period (shader change, step change, pause): the next frame starts anew. */
    fun reset() { last = 0L; win.clear(); period.clear() }

    /** Shader change: the totals of the debug view start again too. */
    fun resetAll() { reset(); totalFrames = 0; totalMissed = 0; totalIgnored = 0; lastWindow = null; publish() }

    fun setStep(id: String) { if (id != step) { step = id; publish() } }

    /** One frame on screen. Returns the 60-frame window it completes, or null. */
    fun onFrame(nowNs: Long, ignored: Boolean = false): Window? {
        val prev = last
        last = nowNs
        if (prev == 0L) return null
        if (ignored) { totalIgnored++; return null }
        val d = nowNs - prev
        win.add(d); period.add(d)
        totalFrames++
        if (win.count < windowFrames) return null
        val w = win.window(targetNs)
        totalMissed += w.missed
        win.clear()
        lastWindow = w
        publish()
        return w
    }

    /** Seconds counted in the current log period. */
    val seconds get() = period.sumNs / 1e9

    /** Log period so far (frames of the fades excluded). */
    fun window() = period.window(targetNs)

    fun resetPeriod() { period.clear() }

    private fun publish() { snapshot = Snapshot(lastWindow, step, halfRate, totalMissed, totalFrames, totalIgnored) }

    companion object {
        const val WINDOW_FRAMES = 60
        const val VSYNC_NS = 16_666_667L
    }
}
