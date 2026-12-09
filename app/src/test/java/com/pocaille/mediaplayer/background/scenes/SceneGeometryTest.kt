package com.pocaille.mediaplayer.background.scenes

import com.pocaille.mediaplayer.background.BackgroundSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** T11: geometry scenes loop (phase 0 = phase 1), move smoothly, scale with the step. */
class SceneGeometryTest {
    // One quad per segment (no cut), so two frames can be compared vertex by vertex.
    private fun star(w: Int, h: Int, phase: Double) = Segments(StarfieldGeometry.STARS, 1e6f).also { StarfieldGeometry().fill(it, w, h, phase) }
    /** Mystify: the glow echoes, then the thin ones, uncut. */
    private fun myst(w: Int, h: Int, phase: Double): Pair<Segments, Segments> {
        val g = Segments(MystifyGeometry.SEGMENTS, 1e6f); val t = Segments(MystifyGeometry.SEGMENTS, 1e6f)
        MystifyGeometry().fill(g, t, w, h, phase)
        return g to t
    }
    private fun maxDiff(a: Pair<Segments, Segments>, b: Pair<Segments, Segments>) = max(maxDiff(a.first, b.first), maxDiff(a.second, b.second))

    private fun maxDiff(a: Segments, b: Segments): Float {
        assertEquals(a.count, b.count)
        var d = 0f
        for (i in 0 until a.count * 4 * Segments.FLOATS) d = max(d, abs(a.data[i] - b.data[i]))
        return d
    }

    @Test fun starfieldPhaseZeroEqualsPhaseOne() {
        assertTrue(maxDiff(star(960, 540, 0.0), star(960, 540, 1.0)) < 1e-3f)
        assertTrue(maxDiff(star(960, 540, 0.37), star(960, 540, 1.37)) < 1e-3f)
    }

    @Test fun mystifyPhaseZeroEqualsPhaseOne() {
        assertTrue(maxDiff(myst(960, 540, 0.0), myst(960, 540, 1.0)) < 1e-3f)
        assertTrue(maxDiff(myst(640, 360, 0.81), myst(640, 360, 1.81)) < 1e-3f)
    }

    @Test fun mystifyMovesSmoothlyAcrossTheSeam() {
        val frame = 1.0 / 60.0 / 90.0
        // last frame of the loop -> first frame: same step as any other frame (a few pixels)
        val seam = maxDiff(myst(960, 540, 1.0 - frame), myst(960, 540, 0.0))
        val mid = maxDiff(myst(960, 540, 0.5 - frame), myst(960, 540, 0.5))
        assertTrue("seam $seam vs $mid", seam < 12f && abs(seam - mid) < 6f)
    }

    @Test fun starfieldFillsTheScreenWithStarsOfSaneSize() {
        val s = star(960, 540, 0.25)
        assertTrue("visible stars ${s.count}", s.count in 900..StarfieldGeometry.STARS)
        for (i in 0 until s.count) {
            val o = i * 4 * Segments.FLOATS
            val hw = s.data[o + 5]
            assertTrue(hw in 0.5f..2.4f)
            assertTrue(s.data[o + 9] in 0f..1f)          // head alpha
            assertEquals(0f, s.data[o + 2 * Segments.FLOATS + 9])  // tail fades out
        }
    }

    @Test fun mystifyDrawsTwoPolygonsWithTrailsInsideTheScreen() {
        val (g, t) = myst(960, 540, 0.6)
        assertEquals(MystifyGeometry.POLYGONS * MystifyGeometry.CORNERS * MystifyGeometry.GLOW_COPIES, g.count)
        assertEquals(MystifyGeometry.SEGMENTS, g.count + t.count)
        for (s in listOf(g, t)) for (i in 0 until s.count * 4) {
            val x = s.data[i * Segments.FLOATS]; val y = s.data[i * Segments.FLOATS + 1]
            assertTrue(x >= -s.reach * 2 && x <= 960 + s.reach * 2 && y >= -s.reach * 2 && y <= 540 + s.reach * 2)
        }
        val cg = Segments(MystifyGeometry.QUADS); val ct = Segments(MystifyGeometry.QUADS)
        MystifyGeometry().fill(cg, ct, 960, 540, 0.6)
        assertTrue(cg.count + ct.count in MystifyGeometry.SEGMENTS + 1 until MystifyGeometry.QUADS)   // long edges cut
    }

    @Test fun mystifyScalesWithTheStep() {
        val big = myst(960, 540, 0.3).first; val small = myst(480, 270, 0.3).first
        // quad half extent = half width + halo (both follow the step) + 1 px of edge smoothing (fixed)
        assertEquals((big.data[2] - 1f) / 2f, small.data[2] - 1f, 1e-3f)
        assertEquals(big.data[5] / 2f, small.data[5], 1e-4f)
    }

    @Test fun triangleWaveBouncesAndLoops() {
        assertEquals(0f, MystifyGeometry.tri(0.0), 1e-6f)
        assertEquals(1f, MystifyGeometry.tri(0.5), 1e-6f)
        assertEquals(MystifyGeometry.tri(0.2), MystifyGeometry.tri(3.2), 1e-6f)
        MystifyGeometry.MOTION.forEach { m -> assertTrue(m[1] == Math.rint(m[1]) && m[3] == Math.rint(m[3])) }
        MystifyGeometry.HUE_TURNS.forEach { assertTrue(it == Math.rint(it)) }
    }

    @Test fun segmentIsACapsuleQuad() {
        val s = Segments(2); s.reach = 1f
        s.add(10f, 20f, 30f, 20f, 2f, 1f, 0.5f, 0.25f, 1f, 0f)
        assertEquals(1, s.count)
        val v = { i: Int, k: Int -> s.data[i * Segments.FLOATS + k] }
        assertEquals(7f, v(0, 0)); assertEquals(23f, v(0, 1))       // start, extended by 3 px, left side
        assertEquals(7f, v(1, 0)); assertEquals(17f, v(1, 1))
        assertEquals(33f, v(2, 0)); assertEquals(33f, v(3, 0))       // end, extended by 3 px
        assertEquals(-3f, v(0, 3)); assertEquals(23f, v(0, 4))       // a, b at the start
        assertEquals(23f, v(2, 3)); assertEquals(-3f, v(2, 4))       // a, b at the end
        assertEquals(1f, v(0, 9)); assertEquals(0f, v(3, 9))
        s.add(0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f); s.add(0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f)
        assertEquals(2, s.count)                                     // full: extra segments dropped
    }

    @Test fun longSegmentIsCutIntoTouchingQuads() {
        val s = Segments(10); s.reach = 1f
        s.add(0f, 0f, 200f, 0f, 1f, 1f, 1f, 1f, 1f, 0f)          // 204 px with the caps: 4 quads of 51 px
        assertEquals(4, s.count)
        val v = { q: Int, i: Int, k: Int -> s.data[(q * 4 + i) * Segments.FLOATS + k] }
        assertEquals(-2f, v(0, 0, 0)); assertEquals(202f, v(3, 2, 0), 1e-3f)
        for (q in 0 until 3) {
            assertEquals(v(q, 2, 0), v(q + 1, 0, 0), 1e-4f)          // the next quad starts where this one ends
            assertEquals(v(q, 2, 3), v(q + 1, 0, 3), 1e-4f)          // same a, b: the capsule is continuous
            assertEquals(v(q, 2, 9), v(q + 1, 0, 9), 1e-4f)          // same alpha
            assertEquals(200f, v(q, 2, 3) + v(q, 2, 4), 1e-3f)        // a + b = length
        }
        assertEquals(0f, v(3, 3, 9))
    }

    @Test fun scenesGoByTheirFileName() {
        assertEquals(BackgroundSpec.Scene("starfield"), BackgroundSpec.ofFile("starfield.scene"))
        assertEquals(BackgroundSpec.Scene("mystify"), BackgroundSpec.ofShader("mystify.scene"))
        assertEquals(BackgroundSpec.Frag("plasma.frag"), BackgroundSpec.ofShader("plasma.frag"))
        assertEquals(BackgroundSpec.Video("loop.mp4"), BackgroundSpec.ofFile("loop.mp4"))
        assertEquals("starfield.scene", BackgroundSpec.Scene("starfield").label)
        assertEquals(listOf("mystify.scene", "starfield.scene"), Scenes.all.map { it.fileName })
        Scenes.all.forEach { assertTrue(com.pocaille.mediaplayer.settings.Defaults.isId(it.id)) }
    }
}
