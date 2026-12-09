package com.pocaille.mediaplayer.hwtest

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Test 5, pure GPU cost: everything rendered into FBOs of a pbuffer context, so no vsync
 * and no window buffer wait end up in the numbers (on screen, glFinish also waits for vsync).
 * path A = shader into a w x h target (the display scaler then costs no GPU time),
 * path B = the same + copy (one texture fetch per pixel) into a 1920x1080 target,
 * copy = the 1080p copy alone, clear = 1080p clear alone.
 */
object OffscreenBench {
    private const val FW = 1920
    private const val FH = 1080
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }
    private val progs = HashMap<String, Int>()
    private val fbos = HashMap<Int, IntArray>()

    fun run(shaders: List<String>, res: List<Pair<Int, Int>>): JSONObject {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        progs.clear(); fbos.clear()

        val out = JSONArray()
        out.put(measure("clear-1080p", "clear", FW, FH, 'C', true))
        out.put(measure("copy-1080p-from-320x180-nearest", "medium", 320, 180, 'R', true))
        out.put(measure("copy-1080p-from-960x540-linear", "medium", 960, 540, 'R', false))
        for (s in listOf("trivial", "medium")) out.put(measure("$s-1920x1080-native", s, FW, FH, 'A', true))
        for (s in shaders) for ((w, h) in res) for (p in listOf('A', 'B'))
            out.put(measure("$s-${w}x$h-$p", s, w, h, p, true))

        EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx)
        return JSONObject().put("wall", Out.now()).put("method", "pbuffer context, FBO targets, glFinish before and after each frame").put("steps", out)
    }

    private fun measure(name: String, shader: String, w: Int, h: Int, path: Char, nearest: Boolean): JSONObject {
        val t = ArrayList<Double>()
        val t0 = System.nanoTime()
        var i = 0
        while (true) {
            GLES20.glFinish()
            val a = System.nanoTime()
            frame(shader, w, h, path, nearest, ((a - t0) / 1e9).toFloat())
            GLES20.glFinish()
            val b = System.nanoTime()
            if (i >= 3) t += (b - a) / 1e6
            i++
            if (t.size >= 40 || (t.size >= 3 && (b - t0) > 4_000_000_000L)) break
        }
        val s = t.sorted()
        return JSONObject().put("name", name).put("shader", shader).put("w", w).put("h", h)
            .put("path", path.toString()).put("filter", if (nearest) "nearest" else "linear").put("frames", s.size)
            .put("gpu_ms_median", s[s.size / 2]).put("gpu_ms_mean", s.average()).put("gpu_ms_p90", s[(s.size * 9) / 10])
            .put("max_fps", 1000.0 / s[s.size / 2])
    }

    private fun frame(shader: String, w: Int, h: Int, path: Char, nearest: Boolean, time: Float) {
        val big = fbo(FW, FH)
        when (path) {
            'C' -> { bind(big, FW, FH) }
            'R' -> { val src = fbo(w, h, shader); bind(big, FW, FH); blit(src[1], nearest) }
            else -> {
                val tgt = if (w == FW && h == FH) big else fbo(w, h)
                bind(tgt, w, h); draw(shader, w, h, time)
                if (path == 'B') { bind(big, FW, FH); blit(tgt[1], nearest) }
            }
        }
    }

    private fun bind(f: IntArray, w: Int, h: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]); GLES20.glViewport(0, 0, w, h)
        GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun draw(shader: String, w: Int, h: Int, time: Float) {
        val p = prog(shader, Shaders.HEADER + Shaders.byName(shader))
        GLES20.glUseProgram(p)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(p, "iResolution"), w.toFloat(), h.toFloat())
        GLES20.glUniform1f(GLES20.glGetUniformLocation(p, "iTime"), time % 60f)
        quadDraw()
    }

    private fun blit(tex: Int, nearest: Boolean) {
        val p = prog("__blit", Shaders.BLIT)
        GLES20.glUseProgram(p)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        val f = if (nearest) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, f)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, f)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(p, "uTex"), 0)
        quadDraw()
    }

    private fun quadDraw() {
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun fbo(w: Int, h: Int, prefill: String? = null): IntArray {
        val key = (w shl 16) or h
        fbos[key]?.let { return it }
        val t = IntArray(1); val f = IntArray(1)
        GLES20.glGenTextures(1, t, 0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glGenFramebuffers(1, f, 0); GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
        val r = intArrayOf(f[0], t[0])
        fbos[key] = r
        if (prefill != null) { bind(r, w, h); draw(prefill, w, h, 1f) }
        return r
    }

    private fun prog(name: String, src: String): Int = progs.getOrPut(name) {
        fun sh(type: Int, s: String): Int { val x = GLES20.glCreateShader(type); GLES20.glShaderSource(x, s); GLES20.glCompileShader(x); return x }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, Shaders.VERTEX))
        GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, src))
        GLES20.glBindAttribLocation(p, 0, "aPos"); GLES20.glLinkProgram(p)
        p
    }
}
