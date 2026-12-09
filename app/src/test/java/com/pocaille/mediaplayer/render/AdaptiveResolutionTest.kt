package com.pocaille.mediaplayer.render

import com.pocaille.mediaplayer.render.AdaptiveResolution.Level
import com.pocaille.mediaplayer.render.ResolutionStep.S320
import com.pocaille.mediaplayer.render.ResolutionStep.S480
import com.pocaille.mediaplayer.render.ResolutionStep.S640
import com.pocaille.mediaplayer.render.ResolutionStep.S960
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class AdaptiveResolutionTest {
    /** A 60-frame window of one second with `missed` missed frames. */
    private fun w(missed: Int = 0) = FrameStats.Window(60, 16.67, if (missed > 0) 34.0 else 18.0, missed, 1.0)
    private val good = w(0)
    private val late = w(6)   // 6 vsyncs out of 66 without a new frame: 9 %

    private fun AdaptiveResolution.feed(n: Int, win: FrameStats.Window = good): List<AdaptiveResolution.Change> =
        (1..n).mapNotNull { onWindow(win) }

    @Test fun twoLateWindowsInARowGoOneStepDown() {
        val a = AdaptiveResolution(S960, S320)
        assertNull(a.onWindow(late))
        val c = a.onWindow(late)
        assertNotNull(c)
        assertEquals(Level(S960, false), c!!.from)
        assertEquals(Level(S640, false), a.level)
        assertFalse(c.trial)
    }

    @Test fun oneLateWindowAloneDoesNothing() {
        val a = AdaptiveResolution(S960, S320)
        repeat(100) { assertNull(a.onWindow(late)); assertNull(a.onWindow(good)) }
        assertEquals(Level(S960, false), a.level)
        assertNull(a.onWindow(w(3)))   // 3 out of 63: 4.8 %, not late
        assertNull(a.onWindow(w(3)))
        assertEquals(S960, a.level.step)
    }

    @Test fun descentGoesStepByStepThenTo30FpsAtTheFloorAndIsHeavy() {
        val a = AdaptiveResolution(S960, S320)
        val seen = a.feed(20, late).map { it.to.id }
        assertEquals(listOf("640x360", "480x270", "320x180", "320x180@30"), seen)
        assertTrue(a.level.halfRate)
        assertEquals(PerfClass.HEAVY, a.perfClass)
        assertTrue(a.stuck)                          // still late at 30 fps: nothing left, no more change
        assertTrue(a.feed(50, late).isEmpty())
    }

    @Test fun lightShaderStartedLowClimbsBackToTheTop() {
        val a = AdaptiveResolution(S960, S320, start = Level(S320, false))
        var t = 0
        while (a.level.step != S960 || a.inTrial) { a.onWindow(good); t++; assertTrue("climb too slow", t < 200) }
        // 3 trials of 20 s each + 10 s of trial each before the next wait starts
        assertTrue("climbed in $t s", t in 60..100)
        assertEquals(PerfClass.LIGHT, a.perfClass)
        assertTrue(a.feed(600).isEmpty())            // at the top: nothing more to try
    }

    @Test fun failedTrialGoesBackAndDoublesTheWait() {
        val a = AdaptiveResolution(S960, S320, start = Level(S640, false))
        val fails = mutableListOf<Int>()
        repeat(6) {
            var n = 0
            while (true) { n++; val c = a.onWindow(good); if (c != null) { assertTrue(c.trial); break } }
            fails += n
            assertEquals(S960, a.level.step)
            assertNull(a.onWindow(late))
            val back = a.onWindow(late)!!
            assertFalse(back.trial)
            assertEquals(Level(S640, false), a.level)
        }
        assertEquals(listOf(20, 40, 80, 160, 320, 640), fails)
        assertEquals(PerfClass.MEDIUM, a.perfClass)
    }

    @Test fun boundsOfTheSheetAndOfTheSettingsAreKept() {
        // shader maxStep 640, render.minStep 480: never 960, never 320
        val a = AdaptiveResolution(S640, S480)
        assertEquals(listOf("640x360", "480x270", "480x270@30"), a.levels.map { it.id })
        a.feed(40, late)
        assertEquals(Level(S480, true), a.level)
        val ups = a.feed(2000).map { it.to.step }
        assertTrue(ups.all { it == S480 || it == S640 })
        assertEquals(S640, a.level.step)
        // a remembered level outside the bounds is brought back inside them
        assertEquals(Level(S640, false), AdaptiveResolution(S640, S480, start = Level(S960, false)).level)
        assertEquals(Level(S480, false), AdaptiveResolution(S640, S480, start = Level(S320, false)).level)
        assertEquals(Level(S480, true), AdaptiveResolution(S640, S480, start = Level(S320, true)).level)
        // 30 fps remembered with a floor of 640x360, the floor is now 320x180: 60 fps at 640x360 again
        assertEquals(Level(S640, false), AdaptiveResolution(S960, S320, start = Level(S640, true)).level)
        assertNull(AdaptiveResolution(S960, S320).onWindow(w(4)))   // 4 of 64 = 6.25 %: late, but alone
        // the sheet wins over minStep: pixel art capped at 320x180 with minStep 480x270
        val p = AdaptiveResolution(S320, S480)
        assertEquals(listOf("320x180", "320x180@30"), p.levels.map { it.id })
        assertEquals(PerfClass.LIGHT, p.perfClass)
    }

    @Test fun disabledNeverChanges() {
        val a = AdaptiveResolution(S960, S320, enabled = false)
        assertTrue(a.feed(100, late).isEmpty())
        assertEquals(Level(S960, false), a.level)
    }

    @Test fun leavingALevelSoonAfterReachingItDoublesTheWait() {
        val a = AdaptiveResolution(S960, S320, start = Level(S640, false))
        a.feed(20)                               // trial to 960
        a.feed(15)                               // trial passed (10 s), 5 s more
        assertFalse(a.inTrial)
        a.onWindow(late); val c = a.onWindow(late)!!
        assertEquals(S640, c.to.step)
        assertEquals(40.0, a.waitSec, 0.0)
    }

    /**
     * Frame intervals drawn at random through FrameStats, per level: the shader is borderline at 960x540
     * (each frame has 9 % odds of taking 2 vsyncs) and fine at 640x360 (0.5 %, the odd long frame of the
     * system). Over 30 minutes: it settles at 640x360, and once settled the step never changes more than
     * once per minute (trials included: a trial and its way back count as two changes).
     */
    @Test fun noOscillationOnNoisyIntervals() {
        for (seed in 1L..20L) {
            val rnd = Random(seed)
            val a = AdaptiveResolution(S960, S320)
            val stats = FrameStats()
            val odds = mapOf(S960 to 0.09, S640 to 0.005, S480 to 0.0, S320 to 0.0)
            var now = 1_000_000_000L
            val changes = mutableListOf<Double>()
            var t = 0.0
            while (t < 1800.0) {
                val long = rnd.nextDouble() < odds.getValue(a.level.step)
                val d = if (long) 2 * FrameStats.VSYNC_NS else FrameStats.VSYNC_NS + rnd.nextInt(3_000_000) - 1_500_000
                now += d; t += d / 1e9
                val win = stats.onFrame(now) ?: continue
                if (a.onWindow(win) != null) { changes += t; stats.reset() }
            }
            assertEquals("seed $seed", S640, a.settled.step)
            val steady = changes.filter { it > 300.0 }
            for (i in 1 until steady.size) {
                val gap = steady[i] - steady[i - 1]
                // a failed trial goes up and comes back within a few seconds: those two count once
                if (gap < AdaptiveResolution.TRIAL_SEC + 2) continue
                assertTrue("seed $seed: two changes ${"%.0f".format(gap)} s apart at ${steady[i].toInt()} s ($changes)", gap >= 60.0)
            }
        }
    }

    @Test fun stableLightShaderWithJitterNeverMoves() {
        val rnd = Random(7)
        val a = AdaptiveResolution(S960, S320)
        val stats = FrameStats()
        var now = 1L
        var changes = 0
        repeat(60 * 60 * 10) {   // 10 minutes
            val d = FrameStats.VSYNC_NS + rnd.nextInt(4_000_000) - 2_000_000 + if (rnd.nextDouble() < 0.01) FrameStats.VSYNC_NS else 0
            now += d
            stats.onFrame(now)?.let { if (a.onWindow(it) != null) changes++ }
        }
        assertEquals(0, changes)
        assertEquals(S960, a.level.step)
    }

    @Test fun fadeFramesAreIgnoredAndHalfRateUsesItsOwnThreshold() {
        val s = FrameStats()
        var now = 1L
        s.onFrame(now)
        repeat(30) { now += FrameStats.VSYNC_NS; assertNull(s.onFrame(now)) }
        repeat(5) { now += 3 * FrameStats.VSYNC_NS; assertNull(s.onFrame(now, ignored = true)) }   // a fade
        var win: FrameStats.Window? = null
        repeat(30) { now += FrameStats.VSYNC_NS; win = s.onFrame(now) ?: win }
        assertEquals(60, win!!.frames)
        assertEquals(0, win!!.missed)
        assertEquals(5L, s.snapshot.ignored)

        s.halfRate = true
        s.onFrame(now)
        win = null
        repeat(60) { now += 2 * FrameStats.VSYNC_NS; win = s.onFrame(now) ?: win }
        assertEquals(0, win!!.missed)                // 33 ms is on time at 30 fps
        assertEquals(30.0, win!!.fps, 0.1)
    }
}
