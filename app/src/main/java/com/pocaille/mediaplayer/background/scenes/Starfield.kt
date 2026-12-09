package com.pocaille.mediaplayer.background.scenes

import com.pocaille.mediaplayer.render.GlScene
import java.util.Random
import kotlin.math.floor
import kotlin.math.min

/**
 * `starfield` (from ss-starfield): stars rushing at the screen, a bright head and a streak that grows as
 * they come near. Every star flies PASSES times per loop at the same speed; at each pass it comes back far
 * away at a new place drawn from a table made once (java.util.Random, fixed seed: same sky on every box,
 * no hash constant). Depth is linear in the phase, so phase 0 = phase 1. Values live here: no preset.
 */
class StarfieldGeometry(private val stars: Int = STARS) {
    /** Place of star i at pass p: x, y on a disc of radius 1 (centre kept clear), and a tint index. */
    private val table = FloatArray(stars * PASSES * 3)
    /** Where each star is in its flight at phase 0 (0..1). */
    private val offset = FloatArray(stars)

    init {
        val rnd = Random(SEED)
        for (i in 0 until stars) {
            offset[i] = rnd.nextFloat()
            for (p in 0 until PASSES) {
                var x: Float; var y: Float
                do { x = rnd.nextFloat() * 2f - 1f; y = rnd.nextFloat() * 2f - 1f } while (x * x + y * y > 1f || x * x + y * y < MIN_R * MIN_R)
                val o = (i * PASSES + p) * 3
                table[o] = x; table[o + 1] = y; table[o + 2] = rnd.nextInt(TINTS.size).toFloat()
            }
        }
    }

    /** Fills `s` for a w x h step at `phase`. */
    fun fill(s: Segments, w: Int, h: Int, phase: Double) {
        s.clear(); s.reach = 1f
        val cx = w * 0.5f; val cy = h * 0.5f
        val f = h * FOCAL
        val px = h / 540f
        for (i in 0 until stars) {
            val u = offset[i] - PASSES * phase            // decreases: the star comes near
            val pass = Math.floorMod(floor(u).toLong(), PASSES.toLong()).toInt()
            val t = (u - floor(u)).toFloat()               // 1 = far, 0 = at the screen
            val z = Z_NEAR + (1f - Z_NEAR) * t
            val o = (i * PASSES + pass) * 3
            val x = table[o]; val y = table[o + 1]
            val zt = min(z + TRAIL, 1f)
            val tx = cx + x / zt * f; val ty = cy + y / zt * f
            if (tx < -8f || tx > w + 8f || ty < -8f || ty > h + 8f) continue   // the tail is nearer the centre
            val hx = cx + x / z * f; val hy = cy + y / z * f
            val fadeIn = smooth((1f - z) / FADE_IN)
            val fadeOut = smooth((z - Z_NEAR) / FADE_OUT)
            val lum = (0.62f + 0.38f * (1f - z)) * fadeIn * fadeOut
            if (lum <= 0.002f) continue
            val hw = px * min(0.55f + 0.06f / z, 2.4f)
            val c = TINTS[table[o + 2].toInt()]
            s.add(hx, hy, tx, ty, hw, c[0], c[1], c[2], lum, 0f)
        }
    }

    companion object {
        const val STARS = 2000
        /** Flights of each star per loop (loop 60 s: one flight in 3 s). */
        const val PASSES = 20
        const val SEED = 0000L
        const val Z_NEAR = 0.04f
        /** Depth between head and tail: the streak. */
        const val TRAIL = 0.035f
        const val FOCAL = 0.36f
        const val MIN_R = 0.06f
        const val FADE_IN = 0.18f
        const val FADE_OUT = 0.06f
        val TINTS = arrayOf(
            floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f),
            floatArrayOf(0.72f, 0.84f, 1f), floatArrayOf(0.8f, 0.95f, 1f), floatArrayOf(1f, 0.86f, 0.7f),
        )

        private fun smooth(x: Float): Float { val c = x.coerceIn(0f, 1f); return c * c * (3f - 2f * c) }
        /** Quads: a streak longer than Segments.PIECE is cut in pieces. */
        const val QUADS = STARS * 3
        fun segments() = Segments(QUADS)
    }
}

class Starfield : GlScene {
    private val geometry = StarfieldGeometry()
    private val segments = StarfieldGeometry.segments()
    private val batch = LineBatch(StarfieldGeometry.QUADS)

    override fun build(): String? = batch.build()
    override fun draw(w: Int, h: Int, phase: Double) {
        geometry.fill(segments, w, h, phase)
        batch.draw(segments, w, h, 0f, 0f)
    }
    override fun release() = batch.release()
}
