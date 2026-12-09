package com.pocaille.mediaplayer.background.scenes

import kotlin.math.sqrt

/**
 * CPU-built batch of thick line segments, drawn as quads by LineBatch (no glLineWidth: GLES 2.0 only
 * promises 1 px lines, and they are not smoothed). Each segment is a capsule: round ends, smooth edges,
 * optional halo. Coordinates in pixels of the step, y up. Plain Kotlin: tested on the JVM.
 *
 * Vertex (FLOATS floats): x, y, across (px from the axis), a (px from the start), b (px from the end),
 * half width (px), r, g, b, alpha. 4 vertices per segment, drawn with the static index list of LineBatch.
 */
class Segments(val max: Int, private val piece: Float = PIECE) {
    init { require(max in 1..MAX_SEGMENTS) }

    val data = FloatArray(max * 4 * FLOATS)
    var count = 0
        private set
    /** Pixels added around the half width (edge smoothing, plus the halo when there is one). */
    var reach = 1f

    fun clear() { count = 0 }

    /**
     * Segment from (x0, y0) to (x1, y1), half width hw, colour rgb, alpha a0 at the start and a1 at the end.
     * A long segment is cut into quads of at most PIECE pixels that touch without overlapping: the Mali-450
     * tiler bins a triangle into every tile of its bounding box, so one long diagonal quad costs thousands
     * of tiles (measured on the box, TESTS.md T11). Each quad is one entry of `count`.
     */
    fun add(x0: Float, y0: Float, x1: Float, y1: Float, hw: Float, r: Float, g: Float, b: Float, a0: Float, a1: Float) {
        if (count >= max) return
        val dx = x1 - x0; val dy = y1 - y0
        val len = sqrt(dx * dx + dy * dy)
        val ux = if (len > 1e-4f) dx / len else 1f
        val uy = if (len > 1e-4f) dy / len else 0f
        val e = hw + reach
        val nx = -uy * e; val ny = ux * e
        val total = len + 2 * e
        val pieces = minOf(max - count, ((total / piece).toInt() + 1))
        var t0 = -e
        var alpha0 = a0
        for (i in 1..pieces) {
            val t1 = if (i == pieces) len + e else -e + total * i / pieces
            val alpha1 = if (i == pieces) a1 else a0 + (a1 - a0) * ((t1 + e) / total)
            val sx = x0 + ux * t0; val sy = y0 + uy * t0
            val ex = x0 + ux * t1; val ey = y0 + uy * t1
            var o = count * 4 * FLOATS
            o = put(o, sx + nx, sy + ny, e, t0, len - t0, hw, r, g, b, alpha0)
            o = put(o, sx - nx, sy - ny, -e, t0, len - t0, hw, r, g, b, alpha0)
            o = put(o, ex + nx, ey + ny, e, t1, len - t1, hw, r, g, b, alpha1)
            put(o, ex - nx, ey - ny, -e, t1, len - t1, hw, r, g, b, alpha1)
            count++
            t0 = t1; alpha0 = alpha1
        }
    }

    private fun put(o: Int, x: Float, y: Float, across: Float, a: Float, bEnd: Float, hw: Float,
                    r: Float, g: Float, b: Float, alpha: Float): Int {
        val d = data
        d[o] = x; d[o + 1] = y; d[o + 2] = across; d[o + 3] = a; d[o + 4] = bEnd; d[o + 5] = hw
        d[o + 6] = r; d[o + 7] = g; d[o + 8] = b; d[o + 9] = alpha
        return o + FLOATS
    }

    companion object {
        const val FLOATS = 10
        /** Longest quad along a segment, in pixels. */
        const val PIECE = 64f
        /** 4 vertices per segment, 16-bit indices. */
        const val MAX_SEGMENTS = 16_000
    }
}
