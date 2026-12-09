package com.pocaille.mediaplayer.background.scenes

import android.opengl.GLES20
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.render.GlProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws a Segments batch as quads (GLES 2.0, Mali-450). Coverage is computed per pixel from the distance
 * to the segment (fragment in mediump: only small distances in pixels, the big one of a long segment is
 * never used), so the width is exact at every step and does not depend on glLineWidth.
 * Blending "screen" (ONE, ONE_MINUS_SRC_COLOR): overlapping lines brighten towards white, never clip hard.
 * GL thread only. Leaves the state as GlProgram expects it (no buffer bound, no blending).
 */
class LineBatch(private val max: Int) {
    private var program = 0
    private var vbo = 0
    private var ibo = 0
    private var uRes = -1
    private var uGlow = -1
    private var uInvHalo = -1
    private val floats: FloatBuffer = ByteBuffer.allocateDirect(max * 4 * Segments.FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun build(): String? {
        val (p, error) = GlProgram.link(VERTEX, FRAGMENT, listOf("aG", "aE", "aC"))
        if (error != null) return error
        program = p
        uRes = GLES20.glGetUniformLocation(p, "uRes")
        uGlow = GLES20.glGetUniformLocation(p, "uGlow")
        uInvHalo = GLES20.glGetUniformLocation(p, "uInvHalo")
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        vbo = ids[0]; ibo = ids[1]
        val idx = ByteBuffer.allocateDirect(max * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in 0 until max) {
            val v = i * 4
            idx.put(v.toShort()); idx.put((v + 1).toShort()); idx.put((v + 2).toShort())
            idx.put((v + 2).toShort()); idx.put((v + 1).toShort()); idx.put((v + 3).toShort())
        }
        idx.position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, max * 6 * 2, idx, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        logLimitsOnce()
        return null
    }

    /** Draws `s` (after a clear to black if `clear`). glow: halo strength (0 = none), halo: its width in pixels. */
    fun draw(s: Segments, w: Int, h: Int, glow: Float, halo: Float, clear: Boolean = true) {
        if (clear) { GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT) }
        if (s.count == 0 || program == 0) return
        val n = minOf(s.count, max)
        floats.position(0); floats.put(s.data, 0, n * 4 * Segments.FLOATS); floats.position(0)
        GLES20.glUseProgram(program)
        GLES20.glUniform2f(uRes, w.toFloat(), h.toFloat())
        GLES20.glUniform1f(uGlow, glow)
        GLES20.glUniform1f(uInvHalo, if (halo > 0f) 1f / halo else 0f)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, n * 4 * Segments.FLOATS * 4, floats, GLES20.GL_STREAM_DRAW)
        val stride = Segments.FLOATS * 4
        GLES20.glEnableVertexAttribArray(0); GLES20.glVertexAttribPointer(0, 4, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glEnableVertexAttribArray(1); GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, stride, 16)
        GLES20.glEnableVertexAttribArray(2); GLES20.glVertexAttribPointer(2, 4, GLES20.GL_FLOAT, false, stride, 24)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_COLOR)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, n * 6, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisableVertexAttribArray(1); GLES20.glDisableVertexAttribArray(2)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun release() {
        if (program != 0) GLES20.glDeleteProgram(program)
        if (vbo != 0) GLES20.glDeleteBuffers(2, intArrayOf(vbo, ibo), 0)
        program = 0; vbo = 0; ibo = 0
    }

    companion object {
        private const val TAG = "LineBatch"
        @Volatile private var limitsLogged = false

        /** GLES 2.0 limits of the native primitives, written once in the log (T11: "to be measured"). */
        private fun logLimitsOnce() {
            if (limitsLogged) return
            limitsLogged = true
            val line = FloatArray(2); val point = FloatArray(2)
            GLES20.glGetFloatv(GLES20.GL_ALIASED_LINE_WIDTH_RANGE, line, 0)
            GLES20.glGetFloatv(GLES20.GL_ALIASED_POINT_SIZE_RANGE, point, 0)
            Log.i(TAG, "GLES limits: line width ${line[0]}..${line[1]} px (aliased only), point size ${point[0]}..${point[1]} px; scenes draw quads")
        }

        const val VERTEX = """
attribute vec4 aG;
attribute vec2 aE;
attribute vec4 aC;
uniform vec2 uRes;
varying vec4 vD;
varying vec3 vC;
void main(){
    vD = vec4(aG.zw, aE);
    vC = aC.rgb * aC.a;
    gl_Position = vec4(aG.xy / uRes * 2.0 - 1.0, 0.0, 1.0);
}"""

        // vD = across, a, b, half width. Distance to the capsule edge: across the axis, and past the nearer
        // end (a or b: the small one is exact in fp16). Colour premultiplied in the vertex shader.
        const val FRAGMENT = """
precision mediump float;
uniform float uGlow;
uniform float uInvHalo;
varying vec4 vD;
varying vec3 vC;
void main(){
    float o = max(max(-vD.y, -vD.z), 0.0);
    float d = length(vec2(vD.x, o)) - vD.w;
    float g = clamp(1.0 - d * uInvHalo, 0.0, 1.0);
    float k = min(clamp(0.5 - d, 0.0, 1.0) + uGlow * g * g, 1.0);
    gl_FragColor = vec4(vC * k, 1.0);
}"""
    }
}
