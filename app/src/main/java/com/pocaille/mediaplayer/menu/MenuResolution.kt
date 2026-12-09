package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.render.AdaptiveResolution
import com.pocaille.mediaplayer.render.FrameStats
import com.pocaille.mediaplayer.render.ResolutionStep

/** Temporary UI budget, never an adaptive decision or a value to persist in perf.json. */
object MenuResolution {
    fun level(normal: AdaptiveResolution.Level, window: FrameStats.Window?, floor: ResolutionStep): AdaptiveResolution.Level {
        // Vsync intervals cannot prove spare GPU time: missing/late samples and a lower settled step
        // are conservative reasons to reserve a rung. No extra half-rate level is introduced.
        val constrained = window == null || window.missed > 0 || window.maxMs >= 20.0 ||
            normal.step != ResolutionStep.S960 || normal.halfRate
        val next = ResolutionStep.ladder.getOrNull(normal.step.ordinal + 1)
        return if (constrained && next != null && next.ordinal <= floor.ordinal) normal.copy(step = next) else normal
    }
}
