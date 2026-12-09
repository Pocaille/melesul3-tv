package com.pocaille.mediaplayer.render

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Process
import com.pocaille.mediaplayer.core.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

/**
 * Draws one `.frag` (contract in GlProgram), or one geometry scene (GlScene, T11), into a RenderTarget, on
 * the GL thread of a GLSurfaceView.
 * A new shader is handed over with request() from any thread: it is compiled at the next frame (no file
 * I/O here: the source comes already read by ShaderLibrary on the io thread). If it does not build, the
 * built-in test pattern is drawn instead and the error goes back to the listener. The listener is called
 * on the GL thread: it must only post.
 * T3: every 60-frame window goes to the listener (adaptive resolution); frames drawn while `counting` is
 * false (fades) are left out; a step change is timed (frames lost between the last frame at the old size
 * and the first at the new one, path A recreates the window surface).
 */
class ShaderRenderer(private val target: RenderTarget, private val listener: Listener) : GLSurfaceView.Renderer {

    interface Listener {
        /** The request was compiled; error != null: it failed and the test pattern is drawn. */
        fun onBuilt(r: Request, error: String?)
        /** Two frames of that request are on screen at the asked step: the fade can come back. */
        fun onReady(r: Request)
        /** A 60-frame window measured at w x h (30 fps if halfRate). */
        fun onWindow(r: Request, w: FrameStats.Window, width: Int, height: Int, halfRate: Boolean) {}
        /** First frame at a new size: `lost` frames were not drawn during the change (ms = the gap). */
        fun onResized(r: Request, from: String, to: String, lost: Int, gapMs: Double) {}
    }

    /** source == null and scene == null: nothing to draw (file missing), the test pattern is drawn. */
    data class Request(val id: Int, val name: String, val source: String?, val meta: ShaderMeta, val scene: (() -> GlScene)? = null)

    @Volatile private var pending: Request? = null
    @Volatile private var resetStats = false
    /** False during a fade through black: those frames are not measured. */
    @Volatile var counting = false
    @Volatile var halfRate = false
    /** Fade through black done here (0 = shader, 1 = black): a black quad at the shader's step instead of a
     *  1080p View alpha that the Mali-450 had to redraw on top of the shader (4 to 15 frames lost per fade). */
    @Volatile var black = 0f
    /** A frame of a request is on screen: the controller may hand the fade over to the GL side. */
    @Volatile var drawn = false
        private set
    private var blackProgram: GlProgram? = null
    private var current: Request? = null
    private var program: GlProgram? = null
    private var scene: GlScene? = null
    private var fallback: GlProgram? = null
    private var noiseTex = 0
    private var width = 1
    private var height = 1
    private var drawnW = 0
    private var drawnH = 0
    private var lastFrameNs = 0L
    private var frame = 0
    private var t0 = System.nanoTime()
    private var framesAtStep = 0
    private var readySent = false
    /** Fade through black (counting false): vsyncs with no new frame, longest gap, last compile time. */
    private var fadeLost = 0
    private var fadeMaxNs = 0L
    private var wasCounting = false
    private var compileMs = 0.0
    private var compileHow = ""
    private val fadeGaps = StringBuilder()
    val stats = FrameStats()

    private val quad: FloatBuffer = newQuad()

    fun request(r: Request) { pending = r }

    /** After a pause: the next interval would count the pause as one long frame. */
    fun onResumed() { resetStats = true }

    /** One explicit HTTP capture. Read on GL, converted/compressed on an HTTP worker. */
    @Volatile private var capturePending: ((com.pocaille.mediaplayer.server.ScreenCapture.Background?) -> Unit)? = null
    fun capture(done: (com.pocaille.mediaplayer.server.ScreenCapture.Background?) -> Unit) { capturePending = done }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // GLSurfaceView starts its thread at nice 0: an upload (HTTP worker, sdcard writeback, Wi-Fi driver)
        // then took vsyncs from it (56 fps during 50 MB, TESTS.md T8b). Same class as the UI thread (-8).
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) } catch (e: Exception) {
            Log.w(TAG, "GL thread priority unchanged (${e.javaClass.simpleName})")
        }
        // New EGL context (first start, or context lost): every GL object is gone, build them again.
        program = null; fallback = null; blackProgram = null; scene = null
        noiseTex = makeNoise()
        if (pending == null) current?.let { pending = it }
        current = null
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        framesAtStep = 0
        stats.reset()
        stats.setStep("${w}x$h")
        Log.i(TAG, "surface ${w}x$h")
    }

    override fun onDrawFrame(gl: GL10?) {
        pending?.let { pending = null; apply(it) }
        if (resetStats) { resetStats = false; stats.reset(); lastFrameNs = 0L }
        if (stats.halfRate != halfRate) stats.halfRate = halfRate
        target.begin(width, height)
        val r = current
        val k = black
        val sc = scene
        val p = if (sc == null) program ?: fallback() else null
        if (r != null && sc != null && k < 0.999f) {
            sc.draw(width, height, LoopClock.phase(System.nanoTime() - t0, r.meta.loopSeconds))
            if (k > 0.001f) drawBlack(k)
        } else if (p == null || r == null || k >= 0.999f) {
            GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        } else {
            draw(p, r.meta)
            if (k > 0.001f) drawBlack(k)
        }
        target.endAndPresent()
        if (r != null && (p != null || sc != null)) drawn = true
        capturePending?.let { done ->
            capturePending = null
            val pixels = try {
                val bytes = ByteBuffer.allocateDirect(width * height * 4)
                GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                if (GLES20.glGetError() == GLES20.GL_NO_ERROR)
                    com.pocaille.mediaplayer.server.ScreenCapture.Background(width, height, rgba = bytes) else null
            } catch (_: Exception) { null }
            done(pixels)
        }
        frame = (frame + 1) % 4096

        if (r != null && target.matches(width, height)) {
            framesAtStep++
            if (framesAtStep >= 2 && !readySent) { readySent = true; listener.onReady(r) }
        }
        val now = System.nanoTime()
        if (r != null && drawnW != 0 && (drawnW != width || drawnH != height) && lastFrameNs != 0L) {
            val gap = now - lastFrameNs
            val per = if (halfRate) 2 * FrameStats.VSYNC_NS else FrameStats.VSYNC_NS
            val lost = ((gap.toDouble() / per).roundToInt() - 1).coerceAtLeast(0)
            listener.onResized(r, "${drawnW}x$drawnH", "${width}x$height", lost, gap / 1e6)
        }
        if (!counting && lastFrameNs != 0L) {
            val gap = now - lastFrameNs
            val per = if (halfRate) 2 * FrameStats.VSYNC_NS else FrameStats.VSYNC_NS
            fadeLost += ((gap.toDouble() / per).roundToInt() - 1).coerceAtLeast(0)
            if (gap > fadeMaxNs) fadeMaxNs = gap
            if (gap > per * 3 / 2 && fadeGaps.length < 120) fadeGaps.append(" %.0f@%d".format(java.util.Locale.ROOT, gap / 1e6, framesAtStep))
        }
        if (counting && !wasCounting && r != null) {
            Log.i(TAG, "fade ${r.name}: lost $fadeLost frames, max gap %.1f ms, compile %.1f ms (%s), gaps ms@frameAtStep:%s"
                .format(java.util.Locale.ROOT, fadeMaxNs / 1e6, compileMs, compileHow, fadeGaps))
            fadeLost = 0; fadeMaxNs = 0L; fadeGaps.setLength(0)
        }
        wasCounting = counting
        drawnW = width; drawnH = height; lastFrameNs = now
        val w = stats.onFrame(now, ignored = !counting)
        if (r != null && w != null) listener.onWindow(r, w, width, height, stats.halfRate)
        if (r != null && stats.seconds >= STATS_SECONDS) {
            Log.i(TAG, "frames ${r.name} at ${width}x$height${if (stats.halfRate) " (30 fps)" else ""}: ${stats.window()}")
            stats.resetPeriod()
        }
    }

    private fun apply(r: Request) {
        program?.release(); program = null
        scene?.release(); scene = null
        val error: String? = if (r.scene != null) {
            val sc = r.scene.invoke()
            val e = try { sc.build() } catch (e: Exception) { "scene: ${e.message}" }
            if (e == null) scene = sc else sc.release()
            e
        } else if (r.source == null) {
            "file missing"
        } else {
            val started = System.nanoTime()
            val built = GlProgram.build(r.source)
            compileMs = (System.nanoTime() - started) / 1e6; compileHow = "GL thread"
            program = built.program
            built.error
        }
        current = r
        t0 = System.nanoTime(); frame = 0
        framesAtStep = 0; readySent = false
        stats.resetAll()
        listener.onBuilt(r, error)
    }

    private fun drawBlack(k: Float) {
        val b = blackProgram ?: GlProgram.build(BLACK).program?.also { blackProgram = it } ?: return
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        b.draw(width, height, 0f, k, 0, noiseTex, quad)   // iPhase carries the black amount
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun fallback(): GlProgram? {
        fallback?.let { return it }
        val b = GlProgram.build(GlProgram.FALLBACK)
        if (b.program == null) Log.e(TAG, "test pattern failed to build: ${b.error}")
        fallback = b.program
        return b.program
    }

    private fun draw(p: GlProgram, meta: ShaderMeta) {
        val elapsed = System.nanoTime() - t0
        p.draw(width, height, LoopClock.time(elapsed, meta.loopSeconds).toFloat(),
            LoopClock.phase(elapsed, meta.loopSeconds).toFloat(), frame, noiseTex, quad)
    }

    companion object {
        private const val TAG = "ShaderRenderer"
        const val NOISE = 64
        const val NOISE_SEED = 0000L
        const val STATS_SECONDS = 5.0
        const val BLACK = "precision mediump float;\nuniform float iPhase;\nvoid main(){ gl_FragColor = vec4(0.0, 0.0, 0.0, iPhase); }\n"

        fun newQuad(): FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
        }

        /** 64x64 RGBA, four independent channels, same seed on every box (repeat + linear). GL thread. */
        fun makeNoise(): Int {
            val bytes = ByteArray(NOISE * NOISE * 4)
            Random(NOISE_SEED).nextBytes(bytes)
            val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes)
            buf.position(0)
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, NOISE, NOISE, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
            return t[0]
        }
    }
}
