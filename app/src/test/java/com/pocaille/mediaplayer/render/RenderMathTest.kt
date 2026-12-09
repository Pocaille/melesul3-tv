package com.pocaille.mediaplayer.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderMathTest {
    private val s = 1_000_000_000L

    @Test fun phaseGoesFromZeroToOneOverTheLoop() {
        assertEquals(0.0, LoopClock.phase(0, 60f), 0.0)
        assertEquals(0.25, LoopClock.phase(15 * s, 60f), 1e-12)
        assertEquals(0.5, LoopClock.phase(10 * s, 20f), 1e-12)
        assertEquals(0.0, LoopClock.phase(60 * s, 60f), 0.0)          // phase 1 = phase 0
        assertEquals(0.5, LoopClock.phase(90 * s, 60f), 1e-12)
    }

    @Test fun phaseStaysBelowOneAndPreciseAfterDays() {
        val week = 7L * 24 * 3600 * s
        val p = LoopClock.phase(week + 30 * s, 60f)
        assertEquals(0.5, p, 1e-9)                                     // no drift: Long arithmetic
        assertTrue(LoopClock.phase(60 * s - 1, 60f) < 1.0)
        assertEquals(59.999999999, LoopClock.time(60 * s - 1, 60f), 1e-9)
        assertEquals(1.5, LoopClock.time(week + 1_500_000_000L, 3f), 1e-9)
    }

    @Test fun badInputsFallBackSafely() {
        assertEquals(0.0, LoopClock.phase(-5 * s, 60f), 0.0)
        assertEquals(0.5, LoopClock.phase(30 * s, Float.NaN), 1e-12)  // default 60 s loop
        assertEquals(0.5, LoopClock.phase(30 * s, 0f), 1e-12)
    }

    @Test fun ladderAndMin() {
        assertEquals(listOf("960x540", "640x360", "480x270", "320x180"), ResolutionStep.ladder.map { it.id })
        assertEquals(ResolutionStep.S320, ResolutionStep.S960.min(ResolutionStep.S320))
        assertEquals(ResolutionStep.S640, ResolutionStep.S640.min(ResolutionStep.S960))
        assertEquals(null, ResolutionStep.of("1920x1080"))
    }

    @Test fun wrapAddsTheContractOnlyToMainImageShaders() {
        val (body, off) = GlProgram.wrap("void mainImage(out vec4 o, in vec2 p){ o = vec4(iPhase); }")
        assertTrue(body.startsWith(GlProgram.HEADER))
        assertTrue(body.contains("uniform sampler2D iNoise;"))
        assertTrue(body.endsWith(GlProgram.FOOTER))
        assertEquals(6, off)
        val own = "precision mediump float;\nvoid main(){ gl_FragColor = vec4(1.0); }"
        assertEquals(own to 0, GlProgram.wrap(own))
    }

    @Test fun errorLinesAreThoseOfTheUserFile() {
        assertEquals("ERROR: 0:3: 'x' : undeclared identifier\nERROR: 0:1: syntax error",
            GlProgram.renumber("ERROR: 0:9: 'x' : undeclared identifier\nERROR: 0:2: syntax error\n", 6))
        assertEquals("0:4: L0001: bad", GlProgram.renumber("0:4: L0001: bad", 0))
    }

    @Test fun fallbackPatternFollowsTheFp16Rules() {
        val code = GlProgram.FALLBACK
        assertTrue(code.contains("iPhase"))
        assertTrue(!code.contains("43758"))
        assertTrue(!Regex("""[0-9.)]\s*[=!]=\s*[-0-9.(]""").containsMatchIn(code))
    }

    @Test fun frameStatsCountsMissedFrames() {
        val f = FrameStats()
        var t = 1_000L
        repeat(61) { f.onFrame(t); t += 16_666_667L }
        f.onFrame(t + 33_000_000L)                                     // one long frame: 3 vsyncs, 2 without a new frame
        val w = f.window()
        assertEquals(61, w.frames)
        assertEquals(2, w.missed)                                      // T3: missed = vsyncs without a new frame
        assertTrue(w.toString(), w.meanMs > 16.6 && w.meanMs < 17.9)
        f.reset()
        assertEquals(0, f.window().frames)
        // T3, seen on the box: 20 ms per frame, never an interval over 25 ms, yet 1 vsync out of 6 is missed
        t = 1_000L
        f.onFrame(t)
        var full: FrameStats.Window? = null
        repeat(60) { t += 20_200_000L; full = f.onFrame(t) ?: full }
        assertEquals(60, full!!.frames)
        assertTrue(full.toString(), full!!.missedPct > 15.0)
    }
}
