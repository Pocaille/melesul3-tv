package com.pocaille.mediaplayer.background.scenes

import com.pocaille.mediaplayer.render.GlScene
import kotlin.math.abs
import kotlin.math.floor

/**
 * `mystify` (from ss-mystify): two four-sided polygons whose corners bounce on the edges of the screen,
 * each followed by a trail of COPIES echoes, neon colours with a soft halo. A corner goes back and forth a
 * whole number of times per loop on each axis (triangle wave of the phase), the hues turn a whole number
 * of times: phase 0 = phase 1. The trail is the same polygons a little earlier, no feedback buffer.
 * Values live here: no preset.
 */
class MystifyGeometry {
    /**
     * Fills `glow` (the newest GLOW_COPIES echoes, with a halo) and `thin` (the older ones, sharp lines only)
     * for a w x h step at `phase`. Measured on the box (TESTS.md T11): the halo is not what costs, so every
     * echo keeps it (GLOW_COPIES = COPIES); `thin` stays for a cheaper variant.
     */
    fun fill(glow: Segments, thin: Segments, w: Int, h: Int, phase: Double) {
        glow.clear(); thin.clear()
        val px = h / 540f
        val hw = HALF_WIDTH * px
        glow.reach = HALO * px + 1f
        thin.reach = 1f
        val mx = MARGIN * h; val my = MARGIN * h
        val xs = FloatArray(CORNERS); val ys = FloatArray(CORNERS)
        for (poly in 0 until POLYGONS) {
            for (k in 0 until COPIES) {
                val ph = phase - k * COPY_STEP
                for (c in 0 until CORNERS) {
                    val m = MOTION[poly * CORNERS + c]
                    xs[c] = mx + (w - 2 * mx) * tri(m[0] + m[1] * ph)
                    ys[c] = my + (h - 2 * my) * tri(m[2] + m[3] * ph)
                }
                val age = k.toFloat() / COPIES
                val alpha = (1f - age) * (1f - age) * 0.85f + 0.15f
                val rgb = hue(HUE0[poly] + HUE_TURNS[poly] * phase + age * HUE_SPREAD[poly])
                val s = if (k < GLOW_COPIES) glow else thin
                for (c in 0 until CORNERS) {
                    val n = (c + 1) % CORNERS
                    s.add(xs[c], ys[c], xs[n], ys[n], hw, rgb[0], rgb[1], rgb[2], alpha, alpha)
                }
            }
        }
    }

    companion object {
        const val POLYGONS = 2
        const val CORNERS = 4
        const val COPIES = 16
        /** Gap between two echoes, in loops (90 s loop: 0.075 s). */
        const val COPY_STEP = 0.075 / 90.0
        const val HALF_WIDTH = 0.9f
        const val HALO = 4f
        const val GLOW = 0.3f
        const val GLOW_COPIES = COPIES
        const val MARGIN = 0.03f
        const val SEGMENTS = POLYGONS * CORNERS * COPIES
        /** Quads: an edge is cut every Segments.PIECE pixels (at most the diagonal of 960x540). */
        const val QUADS = SEGMENTS * 20

        /** Per corner: x start, x round trips per loop, y start, y round trips per loop (whole numbers). */
        val MOTION = arrayOf(
            doubleArrayOf(0.10, 11.0, 0.35, 9.0), doubleArrayOf(0.62, 13.0, 0.08, 14.0),
            doubleArrayOf(0.91, 9.0, 0.71, 12.0), doubleArrayOf(0.33, 15.0, 0.94, 10.0),
            doubleArrayOf(0.47, 12.0, 0.22, 13.0), doubleArrayOf(0.05, 10.0, 0.58, 11.0),
            doubleArrayOf(0.76, 14.0, 0.83, 9.0), doubleArrayOf(0.28, 16.0, 0.41, 15.0),
        )
        val HUE0 = doubleArrayOf(0.13, 0.86)
        val HUE_TURNS = doubleArrayOf(2.0, 3.0)
        val HUE_SPREAD = doubleArrayOf(0.18, -0.16)

        /** 0 -> 1 -> 0 over one unit: a corner bouncing between two walls. */
        fun tri(u: Double): Float { val f = u - floor(u); return (1.0 - abs(2.0 * f - 1.0)).toFloat() }

        /** Saturated hue (0..1, wraps) to RGB, a little white mixed in for a neon look. */
        fun hue(hh: Double): FloatArray {
            val h6 = (hh - floor(hh)) * 6.0
            fun ch(o: Double): Float {
                val d = abs(((h6 + o) % 6.0) - 3.0) - 1.0
                return (d.coerceIn(0.0, 1.0) * 0.85 + 0.15).toFloat()
            }
            return floatArrayOf(ch(0.0), ch(4.0), ch(2.0))
        }
    }
}

class Mystify : GlScene {
    private val geometry = MystifyGeometry()
    private val glow = Segments(MystifyGeometry.QUADS)
    private val thin = Segments(MystifyGeometry.QUADS)
    private val glowBatch = LineBatch(MystifyGeometry.QUADS)
    private val thinBatch = LineBatch(MystifyGeometry.QUADS)

    override fun build(): String? = thinBatch.build() ?: glowBatch.build()
    override fun draw(w: Int, h: Int, phase: Double) {
        geometry.fill(glow, thin, w, h, phase)
        thinBatch.draw(thin, w, h, 0f, 0f)
        glowBatch.draw(glow, w, h, MystifyGeometry.GLOW, MystifyGeometry.HALO * h / 540f, clear = false)
    }
    override fun release() { thinBatch.release(); glowBatch.release() }
}
