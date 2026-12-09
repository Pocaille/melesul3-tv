package com.pocaille.mediaplayer.hwtest

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Test 4: GL strings, limits, declared precision and measured precision (offscreen pbuffer). */
object GlInfo {
    fun run(): JSONObject {
        val j = JSONObject()
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        EGL14.eglInitialize(dpy, ver, 0, ver, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE
        ), 0, cfgs, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0],
            intArrayOf(EGL14.EGL_WIDTH, 64, EGL14.EGL_HEIGHT, 4, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)

        j.put("egl_version", "${ver[0]}.${ver[1]}")
        j.put("egl_extensions", JSONArray(EGL14.eglQueryString(dpy, EGL14.EGL_EXTENSIONS).split(' ').filter { it.isNotBlank() }.sorted()))
        j.put("gl_vendor", GLES20.glGetString(GLES20.GL_VENDOR))
        j.put("gl_renderer", GLES20.glGetString(GLES20.GL_RENDERER))
        j.put("gl_version", GLES20.glGetString(GLES20.GL_VERSION))
        j.put("glsl_version", GLES20.glGetString(GLES20.GL_SHADING_LANGUAGE_VERSION))
        j.put("gl_extensions", JSONArray(GLES20.glGetString(GLES20.GL_EXTENSIONS).split(' ').filter { it.isNotBlank() }.sorted()))

        val limits = JSONObject()
        fun gi(name: String, e: Int, k: Int = 1) {
            val v = IntArray(k); GLES20.glGetIntegerv(e, v, 0)
            limits.put(name, if (k == 1) v[0] else JSONArray(v.toList()))
        }
        gi("MAX_TEXTURE_SIZE", GLES20.GL_MAX_TEXTURE_SIZE)
        gi("MAX_RENDERBUFFER_SIZE", GLES20.GL_MAX_RENDERBUFFER_SIZE)
        gi("MAX_VIEWPORT_DIMS", GLES20.GL_MAX_VIEWPORT_DIMS, 2)
        gi("MAX_TEXTURE_IMAGE_UNITS", GLES20.GL_MAX_TEXTURE_IMAGE_UNITS)
        gi("MAX_VERTEX_TEXTURE_IMAGE_UNITS", GLES20.GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS)
        gi("MAX_FRAGMENT_UNIFORM_VECTORS", GLES20.GL_MAX_FRAGMENT_UNIFORM_VECTORS)
        gi("MAX_VERTEX_UNIFORM_VECTORS", GLES20.GL_MAX_VERTEX_UNIFORM_VECTORS)
        gi("MAX_VARYING_VECTORS", GLES20.GL_MAX_VARYING_VECTORS)
        gi("MAX_VERTEX_ATTRIBS", GLES20.GL_MAX_VERTEX_ATTRIBS)
        j.put("limits", limits)

        val prec = JSONObject()
        for ((sn, st) in listOf("vertex" to GLES20.GL_VERTEX_SHADER, "fragment" to GLES20.GL_FRAGMENT_SHADER)) {
            val o = JSONObject()
            for ((pn, pt) in listOf("LOW_FLOAT" to GLES20.GL_LOW_FLOAT, "MEDIUM_FLOAT" to GLES20.GL_MEDIUM_FLOAT,
                    "HIGH_FLOAT" to GLES20.GL_HIGH_FLOAT, "LOW_INT" to GLES20.GL_LOW_INT,
                    "MEDIUM_INT" to GLES20.GL_MEDIUM_INT, "HIGH_INT" to GLES20.GL_HIGH_INT)) {
                val r = IntArray(2); val p = IntArray(1)
                GLES20.glGetShaderPrecisionFormat(st, pt, r, 0, p, 0)
                o.put(pn, JSONObject().put("range_log2", JSONArray(listOf(r[0], r[1]))).put("precision_bits", p[0]))
            }
            prec.put(sn, o)
        }
        j.put("precision_declared", prec)

        // Compile checks.
        val comp = JSONObject()
        comp.put("fragment_highp", compileLog("precision highp float; void main(){ gl_FragColor = vec4(1.0); }"))
        for (s in listOf("trivial", "medium", "heavy", "band", "scale")) comp.put(s, compileLog(Shaders.HEADER + Shaders.byName(s)))
        j.put("compile", comp)

        // Measured precision: pixel k is red when (1 + 2^-k) - 1 > 0, i.e. the mantissa has at least k bits.
        j.put("precision_measured_fragment", JSONObject()
            .put("mediump_mantissa_bits", mantissaBits("mediump"))
            .put("highp_mantissa_bits", if (comp.getString("fragment_highp") == "ok") mantissaBits("highp") else JSONObject.NULL)
            .put("method", "largest k with (1.0 + exp2(-k)) - 1.0 > 0 in the fragment shader, uniform 1.0 to avoid constant folding"))

        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx)
        return j
    }

    private fun compileLog(src: String): String {
        val s = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        val r = if (ok[0] != 0) "ok" else "error: " + GLES20.glGetShaderInfoLog(s)
        GLES20.glDeleteShader(s)
        return r
    }

    private fun mantissaBits(p: String): Int {
        val fs = "precision $p float; uniform float uOne;\n" +
            "void main(){ float k = floor(gl_FragCoord.x); float x = (uOne + exp2(-k)) - uOne;\n" +
            " gl_FragColor = vec4(x > 0.0 ? 1.0 : 0.0, 0.0, 0.0, 1.0); }"
        val vs = "attribute vec2 aPos; void main(){ gl_Position = vec4(aPos, 0.0, 1.0); }"
        fun sh(t: Int, src: String): Int { val s = GLES20.glCreateShader(t); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s); return s }
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, sh(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(prog, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glBindAttribLocation(prog, 0, "aPos")
        GLES20.glLinkProgram(prog)
        val ok = IntArray(1); GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) return -1
        GLES20.glUseProgram(prog)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uOne"), 1f)
        val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); quad.position(0)
        GLES20.glViewport(0, 0, 64, 4)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        val px = ByteBuffer.allocateDirect(64 * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, 64, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px)
        var bits = 0
        for (k in 1 until 64) if ((px.get(k * 4).toInt() and 0xff) > 127) bits = k else break
        return bits
    }
}
