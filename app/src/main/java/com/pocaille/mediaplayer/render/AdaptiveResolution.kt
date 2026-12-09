package com.pocaille.mediaplayer.render

/** Cost class of a shader (PLAN.md 5.2): light = 960x540 at 60 fps, medium = 640x360, heavy = less or 30 fps. */
enum class PerfClass {
    LIGHT, MEDIUM, HEAVY;

    val id get() = name.lowercase()

    companion object {
        fun of(s: String?): PerfClass? = values().firstOrNull { it.id == s }
        /** Class of a shader that holds 60 fps at `step` and no higher (performance-limited). */
        fun ofStep(step: ResolutionStep) = when (step) {
            ResolutionStep.S960 -> LIGHT
            ResolutionStep.S640 -> MEDIUM
            else -> HEAVY
        }
    }
}

/**
 * Resolution chosen at run time for one shader (PLAN.md 4.3). Pure logic, no clock: time is the sum of the
 * seconds of the 60-frame windows it is given (frames of the fades are not in them), so a pause or a fade
 * never counts as "stable", and the tests feed it made-up windows.
 *
 * Levels, best first: every step from `top` down to `floor` at 60 fps, then `floor` at 30 fps (one frame out
 * of two). A window is late when more than 5 % of its frames are missed.
 *  - 2 late windows in a row: one level down.
 *  - `wait` seconds without a late window (20 s at first): trial of the level above. The trial fails if 2
 *    late windows come in a row in its first TRIAL_SEC seconds: back down, wait doubled (20, 40, 80 s...,
 *    at most MAX_WAIT_SEC). A level left less than 60 s after it was reached counts as a failed trial too.
 *  - top = the smaller of the shader's maxStep and render.maxStep; floor = render.minStep (never above top).
 * UI thread (one call per second).
 */
class AdaptiveResolution(
    val top: ResolutionStep,
    floor: ResolutionStep,
    start: Level? = null,
    waitSec: Double = BASE_WAIT_SEC,
    val enabled: Boolean = true,
) {
    data class Level(val step: ResolutionStep, val halfRate: Boolean) {
        val id get() = step.id + if (halfRate) "@30" else ""
        override fun toString() = id
    }

    /** A level change to apply. `trial`: the new level is on trial (not proven, not worth remembering yet). */
    data class Change(val from: Level, val to: Level, val reason: String, val trial: Boolean)

    val floor: ResolutionStep = if (floor.ordinal < top.ordinal) top else floor
    val levels: List<Level> = ResolutionStep.ladder.filter { it.ordinal in top.ordinal..this.floor.ordinal }.map { Level(it, false) } +
        Level(this.floor, true)

    private var index = start?.let(::indexOf) ?: 0
    val level get() = levels[index]

    var waitSec = waitSec.coerceIn(BASE_WAIT_SEC, MAX_WAIT_SEC)
        private set
    private var clock = 0.0           // seconds of windows seen
    private var lateRun = 0
    private var stableSec = 0.0
    private var trialFrom = -1        // index we came from while a trial runs, -1 = none
    private var trialSec = 0.0
    private var reachedAt = 0.0       // clock when the current level was reached by going up
    private var cameUp = false
    /** At 30 fps on the floor and still late: nothing left to lower. */
    var stuck = false
        private set

    /** Best level that holds so far (a level on trial is not proven yet). */
    val settled: Level get() = if (trialFrom >= 0) levels[trialFrom] else level

    /** Class seen at run time: 30 fps = heavy; below top = class of the step that holds; at top = light. */
    val perfClass: PerfClass get() {
        val l = settled
        return when {
            l.halfRate -> PerfClass.HEAVY
            l.step == top -> PerfClass.LIGHT
            else -> PerfClass.ofStep(l.step)
        }
    }

    val inTrial get() = trialFrom >= 0
    val atFloor get() = index == levels.size - 1

    /** A remembered level brought inside the bounds of today (settings or sheet may have changed). */
    private fun indexOf(l: Level): Int {
        levels.indexOf(l).takeIf { it >= 0 }?.let { return it }
        return when {
            l.step.ordinal < top.ordinal -> 0
            l.step.ordinal < floor.ordinal -> levels.indexOf(Level(l.step, false))   // 30 fps above today's floor: 60 fps there
            else -> levels.size - 2 + if (l.halfRate) 1 else 0                       // at or below the floor
        }
    }

    /** One 60-frame window measured at the current level. Returns the change to apply, or null. */
    fun onWindow(w: FrameStats.Window): Change? {
        if (!enabled || w.frames == 0) return null
        clock += w.seconds
        val late = w.missedPct > LATE_PCT
        if (late) { lateRun++; stableSec = 0.0 } else { lateRun = 0; stableSec += w.seconds }

        if (trialFrom >= 0) {
            trialSec += w.seconds
            if (lateRun >= LATE_WINDOWS) return failTrial("trial failed")
            if (trialSec >= TRIAL_SEC) { trialFrom = -1; return null }   // trial passed: the level is proven
            return null
        }
        if (lateRun >= LATE_WINDOWS) {
            if (atFloor) {
                stuck = true
                lateRun = 0
                return null
            }
            val from = level
            val quick = cameUp && clock - reachedAt < HOLD_SEC
            if (quick) waitSec = (waitSec * 2).coerceAtMost(MAX_WAIT_SEC)
            move(index + 1, up = false)
            return Change(from, level, "%d late windows (%.1f%% missed)%s".format(java.util.Locale.ROOT, LATE_WINDOWS, w.missedPct,
                if (quick) ", left ${HOLD_SEC.toInt()} s after going up: next try in ${waitSec.toInt()} s" else ""), trial = false)
        }
        if (index > 0 && stableSec >= waitSec) {
            val from = level
            trialFrom = index; trialSec = 0.0
            move(index - 1, up = true)
            return Change(from, level, "${waitSec.toInt()} s stable, trial", trial = true)
        }
        return null
    }

    private fun failTrial(why: String): Change {
        val from = level
        val back = trialFrom
        trialFrom = -1
        waitSec = (waitSec * 2).coerceAtMost(MAX_WAIT_SEC)
        move(back, up = false)
        return Change(from, level, "$why, next try in ${waitSec.toInt()} s", trial = false)
    }

    private fun move(to: Int, up: Boolean) {
        index = to.coerceIn(0, levels.size - 1)
        lateRun = 0; stableSec = 0.0
        cameUp = up
        if (up) reachedAt = clock
    }

    companion object {
        const val LATE_PCT = 5.0
        const val LATE_WINDOWS = 2
        const val BASE_WAIT_SEC = 20.0
        const val MAX_WAIT_SEC = 640.0
        const val TRIAL_SEC = 10.0
        const val HOLD_SEC = 60.0
    }
}
