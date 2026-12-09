package com.pocaille.mediaplayer.render

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import java.util.Locale

/**
 * Bench mode (PLAN.md 5.4, method of HWTEST.md test 5): the real GPU cost of a shader, without the vsync
 * that caps the on-screen rate. Own pbuffer EGL context on the calling thread (never the UI or the view's GL
 * thread), one FBO per step, 3 frames of warm-up then FRAMES frames, each between two glFinish; median ms
 * per frame. The on-screen background must be paused meanwhile (shared GPU). No file I/O: sources come in,
 * results go out.
 */
object ShaderBench {
    const val FRAMES = 30
    const val WARMUP = 3
    /** Under this, a step holds 60 fps with margin (PLAN.md 5.4). */
    const val BUDGET_60_MS = 12.0
    /** Under this, the floor holds 30 fps (one frame out of two, 33 ms). */
    const val BUDGET_30_MS = 28.0

    /** scene != null: a geometry scene (GlScene), its CPU work is measured with the GPU one. */
    data class Item(val name: String, val source: String?, val meta: ShaderMeta, val scene: (() -> GlScene)? = null)

    data class Result(val name: String, val maxStep: ResolutionStep, val msPerStep: Map<ResolutionStep, Double>, val error: String?) {
        /** light / medium / heavy from the ms at 960x540 and 640x360 (PLAN.md 5.2); null if not built. */
        val perfClass: PerfClass? get() {
            if (error != null || msPerStep.isEmpty()) return null
            return when {
                (msPerStep[ResolutionStep.S960] ?: 1e9) < BUDGET_60_MS -> PerfClass.LIGHT
                (msPerStep[ResolutionStep.S640] ?: 1e9) < BUDGET_60_MS -> PerfClass.MEDIUM
                else -> PerfClass.HEAVY
            }
        }

        /** Highest step allowed by the sheet that holds 60 fps; else the floor at 30 fps; else "too heavy". */
        val advised: String get() {
            if (error != null) return "-"
            ResolutionStep.ladder.filter { it.ordinal >= maxStep.ordinal }.firstOrNull { (msPerStep[it] ?: 1e9) < BUDGET_60_MS }?.let { return it.id }
            return if ((msPerStep[ResolutionStep.S320] ?: 1e9) < BUDGET_30_MS) "320x180 @30 fps" else "too heavy"
        }

        override fun toString() = "$name: " + (error?.let { "ERROR $it" } ?: (ResolutionStep.ladder.joinToString(" ") {
            "%s %.1f ms".format(Locale.ROOT, it.id, msPerStep[it] ?: Double.NaN)
        } + ", ${perfClass?.id}, advised $advised"))
    }

    /** Measures every item at every step; `progress` gets each result as soon as it is known. */
    fun run(items: List<Item>, steps: List<ResolutionStep> = ResolutionStep.ladder, progress: (Result) -> Unit = {}): List<Result> {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(dpy, surf, surf, ctx)
        val out = ArrayList<Result>()
        try {
            val noise = ShaderRenderer.makeNoise()
            val quad = ShaderRenderer.newQuad()
            val fbos = steps.associateWith { fbo(it.width, it.height) }
            for (item in items) {
                val r = measure(item, steps, fbos, noise, quad)
                out += r; progress(r)
            }
            fbos.values.forEach { GLES20.glDeleteFramebuffers(1, intArrayOf(it[0]), 0); GLES20.glDeleteTextures(1, intArrayOf(it[1]), 0) }
            GLES20.glDeleteTextures(1, intArrayOf(noise), 0)
        } finally {
            EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(dpy, surf); EGL14.eglDestroyContext(dpy, ctx)
        }
        return out
    }

    private fun measure(item: Item, steps: List<ResolutionStep>, fbos: Map<ResolutionStep, IntArray>, noise: Int, quad: java.nio.FloatBuffer): Result {
        item.scene?.let { return measureScene(item, it.invoke(), steps, fbos) }
        val src = item.source ?: return Result(item.name, item.meta.maxStep, emptyMap(), "file missing")
        val b = GlProgram.build(src)
        val p = b.program ?: return Result(item.name, item.meta.maxStep, emptyMap(), b.error?.lineSequence()?.firstOrNull() ?: "build failed")
        val ms = LinkedHashMap<ResolutionStep, Double>()
        for (s in steps) {
            val f = fbos.getValue(s)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]); GLES20.glViewport(0, 0, s.width, s.height)
            val t = ArrayList<Double>()
            for (i in 0 until WARMUP + FRAMES) {
                val e = i * FrameStats.VSYNC_NS
                GLES20.glFinish()
                val a = System.nanoTime()
                p.draw(s.width, s.height, LoopClock.time(e, item.meta.loopSeconds).toFloat(),
                    LoopClock.phase(e, item.meta.loopSeconds).toFloat(), i, noise, quad)
                GLES20.glFinish()
                if (i >= WARMUP) t += (System.nanoTime() - a) / 1e6
            }
            ms[s] = t.sorted()[t.size / 2]
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        p.release()
        return Result(item.name, item.meta.maxStep, ms, null)
    }

    private fun measureScene(item: Item, scene: GlScene, steps: List<ResolutionStep>, fbos: Map<ResolutionStep, IntArray>): Result {
        val error = try { scene.build() } catch (e: Exception) { "scene: ${e.message}" }
        if (error != null) { scene.release(); return Result(item.name, item.meta.maxStep, emptyMap(), error.lineSequence().firstOrNull()) }
        val ms = LinkedHashMap<ResolutionStep, Double>()
        for (s in steps) {
            val f = fbos.getValue(s)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]); GLES20.glViewport(0, 0, s.width, s.height)
            val t = ArrayList<Double>()
            for (i in 0 until WARMUP + FRAMES) {
                GLES20.glFinish()
                val a = System.nanoTime()
                scene.draw(s.width, s.height, LoopClock.phase(i * FrameStats.VSYNC_NS, item.meta.loopSeconds))
                GLES20.glFinish()
                if (i >= WARMUP) t += (System.nanoTime() - a) / 1e6
            }
            ms[s] = t.sorted()[t.size / 2]
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        scene.release()
        return Result(item.name, item.meta.maxStep, ms, null)
    }

    private fun fbo(w: Int, h: Int): IntArray {
        val t = IntArray(1); val f = IntArray(1)
        GLES20.glGenTextures(1, t, 0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glGenFramebuffers(1, f, 0); GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0)
        return intArrayOf(f[0], t[0])
    }

    /** Markdown table of bench/report.md (PLAN.md 5.4): shader, ms per step, class, advised step. */
    fun markdown(results: List<Result>): String {
        val sb = StringBuilder()
        sb.append("| Shader | Sheet max | ").append(ResolutionStep.ladder.joinToString(" | ") { "${it.id} ms" }).append(" | Class | Advised |\n")
        sb.append("|---|---|").append(ResolutionStep.ladder.joinToString("") { "---:|" }).append("---|---|\n")
        for (r in results) {
            sb.append("| ").append(r.name).append(" | ").append(r.maxStep.id).append(" | ")
            if (r.error != null) {
                sb.append(ResolutionStep.ladder.joinToString(" | ") { "-" }).append(" | build error | - |\n")
                continue
            }
            sb.append(ResolutionStep.ladder.joinToString(" | ") { s -> r.msPerStep[s]?.let { "%.1f".format(Locale.ROOT, it) } ?: "-" })
            sb.append(" | ").append(r.perfClass?.id).append(" | ").append(r.advised).append(" |\n")
        }
        return sb.toString()
    }
}
