package com.pocaille.mediaplayer.hwtest

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * One measured configuration.
 * path 'A' = surface created at w x h, display hardware scales it (setFixedSize)
 *      'B' = full-size surface, shader drawn into a w x h FBO, then copied to 1080p
 *      'R' = 1080p copy only (texture w x h already filled)
 *      'C' = 1080p clear only (baseline: cost of a full-size frame on a tiler)
 */
class Step(
    val name: String, val shader: String, val w: Int, val h: Int, val path: Char,
    val nearest: Boolean = true,
    val frames: Int = 60, val maxMs: Long = 8000,
    val finish: Boolean = true // glFinish around the draw: GPU time per frame. false = natural pipelining.
)

class GlRunner(
    private val view: GLSurfaceView,
    private val steps: List<Step>,
    private val fullW: Int, private val fullH: Int,
    private val listener: Listener,
    private val windowMs: Long = 0L
) : GLSurfaceView.Renderer {

    interface Listener {
        fun onStepDone(step: Step, result: JSONObject) {}
        fun onAllDone(results: JSONArray) {}
        fun onWindow(step: Step, stats: JSONObject) {}
    }

    private class Prog(val id: Int, val uRes: Int, val uTime: Int, val uTex: Int)

    private val main = Handler(Looper.getMainLooper())
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }
    private val programs = HashMap<String, Prog?>()
    private val fbos = HashMap<Int, IntArray>() // (w shl 16 or h) -> [fbo, tex]
    private val errors = HashMap<String, String>()
    private val results = JSONArray()
    private val t0 = System.nanoTime()

    private var surfW = 0
    private var surfH = 0
    private var idx = 0
    private var requested = false
    private var phase = 0 // 0 = new step, 1 = warm-up, 2 = measuring
    private var phaseStart = 0L
    private var count = 0
    private var lastFrame = 0L
    private val gpu = ArrayList<Float>()
    private val gpuShader = ArrayList<Float>()
    private val intervals = ArrayList<Float>()
    private var winStart = 0L
    private var winFrames = 0
    private var winGpu = 0.0
    private var winMaxInterval = 0f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        programs.clear(); fbos.clear()
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        surfW = w; surfH = h
        Log.i(Out.TAG, "surface $w x $h")
    }

    override fun onDrawFrame(gl: GL10?) {
        if (idx >= steps.size) { clear(0f); return }
        val s = steps[idx]
        val ww = if (s.path == 'A') s.w else fullW
        val wh = if (s.path == 'A') s.h else fullH
        if (surfW != ww || surfH != wh) {
            if (!requested) { requested = true; main.post { view.holder.setFixedSize(ww, wh) } }
            clear(0f); return
        }
        val now = System.nanoTime()
        if (phase == 0) { phase = 1; phaseStart = now; count = 0 }

        if (s.finish) GLES20.glFinish()
        val a = System.nanoTime()
        val mid = draw(s)
        if (s.finish) GLES20.glFinish()
        val b = System.nanoTime()
        val dt = (b - a) / 1e6f

        if (phase == 1) {
            count++
            if (count >= 10 && now - phaseStart > 1_500_000_000L) {
                phase = 2; phaseStart = now; count = 0
                gpu.clear(); gpuShader.clear(); intervals.clear()
                winStart = now; winFrames = 0; winGpu = 0.0; winMaxInterval = 0f
            }
        } else {
            gpu += dt
            if (s.path == 'B' && mid > 0) gpuShader += (mid - a) / 1e6f
            if (lastFrame != 0L) {
                val iv = (now - lastFrame) / 1e6f
                intervals += iv
                if (iv > winMaxInterval) winMaxInterval = iv
            }
            count++
            winFrames++; winGpu += dt
            if (intervals.size > 20000) intervals.subList(0, 10000).clear()
            if (gpu.size > 20000) gpu.subList(0, 10000).clear()
            if (windowMs > 0 && now - winStart >= windowMs * 1_000_000L) {
                val sec = (now - winStart) / 1e9
                val st = JSONObject()
                    .put("t_s", (now - t0) / 1e9)
                    .put("frames", winFrames)
                    .put("fps", winFrames / sec)
                    .put("gpu_ms_mean", if (s.finish) winGpu / winFrames else JSONObject.NULL)
                    .put("max_interval_ms", winMaxInterval.toDouble())
                main.post { listener.onWindow(s, st) }
                winStart = now; winFrames = 0; winGpu = 0.0; winMaxInterval = 0f
            }
            if (count >= s.frames || ((now - phaseStart) / 1_000_000L > s.maxMs && count >= 5)) finishStep(s)
        }
        lastFrame = now
    }

    private fun finishStep(s: Step) {
        val r = JSONObject()
            .put("name", s.name).put("shader", s.shader).put("w", s.w).put("h", s.h)
            .put("path", s.path.toString()).put("filter", if (s.nearest) "nearest" else "linear")
            .put("frames", gpu.size)
        errors[s.shader]?.let { r.put("error", it) }
        if (gpu.isNotEmpty()) {
            val g = gpu.sorted()
            r.put("gpu_ms_mean", g.average()).put("gpu_ms_median", g[g.size / 2])
                .put("gpu_ms_p90", g[(g.size * 9) / 10]).put("gpu_ms_min", g[0])
                .put("max_fps_from_gpu", 1000.0 / g[g.size / 2])
        }
        if (gpuShader.isNotEmpty()) r.put("shader_pass_ms_mean", gpuShader.average())
        if (intervals.isNotEmpty()) {
            val m = intervals.average()
            r.put("interval_ms_mean", m).put("fps_on_screen", 1000.0 / m)
        }
        results.put(r)
        Log.i(Out.TAG, "step $r")
        val done = r
        main.post { listener.onStepDone(s, done) }
        idx++; phase = 0; requested = false; lastFrame = 0L
        if (idx >= steps.size) main.post { listener.onAllDone(results) }
    }

    /** Returns the time after the shader pass (path B only, else 0). */
    private fun draw(s: Step): Long {
        val time = (((System.nanoTime() - t0) / 1e9) % 60.0).toFloat()
        when (s.path) {
            'A' -> {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, s.w, s.h)
                clear(0f)
                drawProg(s.shader, s.w, s.h, time)
            }
            'B' -> {
                val f = fbo(s.w, s.h)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
                GLES20.glViewport(0, 0, s.w, s.h)
                clear(0f)
                drawProg(s.shader, s.w, s.h, time)
                var mid = 0L
                if (s.finish) { GLES20.glFinish(); mid = System.nanoTime() }
                blitToScreen(f[1], s.nearest)
                return mid
            }
            'R' -> {
                val f = fbo(s.w, s.h, prefill = s.shader)
                blitToScreen(f[1], s.nearest)
            }
            else -> {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, fullW, fullH)
                clear(0.5f + 0.5f * kotlin.math.sin(time))
            }
        }
        return 0L
    }

    private fun clear(v: Float) {
        GLES20.glClearColor(v * 0.2f, 0f, v * 0.3f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun blitToScreen(tex: Int, nearest: Boolean) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, fullW, fullH)
        clear(0f)
        val p = prog("__blit") ?: return
        GLES20.glUseProgram(p.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        val f = if (nearest) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, f)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, f)
        if (p.uTex >= 0) GLES20.glUniform1i(p.uTex, 0)
        quadDraw()
    }

    private fun drawProg(name: String, w: Int, h: Int, time: Float) {
        val p = prog(name) ?: return
        GLES20.glUseProgram(p.id)
        if (p.uRes >= 0) GLES20.glUniform2f(p.uRes, w.toFloat(), h.toFloat())
        if (p.uTime >= 0) GLES20.glUniform1f(p.uTime, time)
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
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
        val st = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (st != GLES20.GL_FRAMEBUFFER_COMPLETE) Log.e(Out.TAG, "FBO $w x $h incomplete: $st")
        if (prefill != null) {
            GLES20.glViewport(0, 0, w, h)
            drawProg(prefill, w, h, 1f)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        val r = intArrayOf(f[0], t[0])
        fbos[key] = r
        return r
    }

    private fun prog(name: String): Prog? {
        if (programs.containsKey(name)) return programs[name]
        val src = if (name == "__blit") Shaders.BLIT else Shaders.HEADER + Shaders.byName(name)
        val id = build(name, src)
        val p = if (id == 0) null else Prog(
            id, GLES20.glGetUniformLocation(id, "iResolution"),
            GLES20.glGetUniformLocation(id, "iTime"), GLES20.glGetUniformLocation(id, "uTex")
        )
        programs[name] = p
        return p
    }

    private fun build(name: String, src: String): Int {
        val vs = compile(name, GLES20.GL_VERTEX_SHADER, Shaders.VERTEX)
        val fs = compile(name, GLES20.GL_FRAGMENT_SHADER, src)
        if (vs == 0 || fs == 0) return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs); GLES20.glAttachShader(p, fs)
        GLES20.glBindAttribLocation(p, 0, "aPos")
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { errors[name] = "link: " + GLES20.glGetProgramInfoLog(p); Log.e(Out.TAG, errors[name]!!); return 0 }
        return p
    }

    private fun compile(name: String, type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { errors[name] = "compile: " + GLES20.glGetShaderInfoLog(s); Log.e(Out.TAG, errors[name]!!); return 0 }
        return s
    }
}
