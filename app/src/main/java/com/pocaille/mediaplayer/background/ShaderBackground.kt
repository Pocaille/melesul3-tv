package com.pocaille.mediaplayer.background

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.ViewGroup
import android.widget.FrameLayout
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.render.AdaptiveResolution
import com.pocaille.mediaplayer.render.Filter
import com.pocaille.mediaplayer.render.FrameStats
import com.pocaille.mediaplayer.render.ResolutionStep
import com.pocaille.mediaplayer.render.ShaderRenderer
import com.pocaille.mediaplayer.render.SurfaceRenderTarget
import com.pocaille.mediaplayer.settings.Settings

/**
 * Background made of `.frag` shaders and geometry scenes (T11): one GLSurfaceView kept for the whole life of the background, the
 * shaders follow one another in it (no surface rebuilt between two shaders, the EGL context is kept on
 * pause). play() is called while the screen is black; the callbacks come back on the UI thread.
 * T3: setLevel() changes the step (path A: the surface is resized) and the frame rate: at 30 fps the view
 * renders on demand, one vsync out of two (Choreographer); Android clamps eglSwapInterval to 1.
 */
class ShaderBackground(private val ctx: Context, initialStep: ResolutionStep) : Background {

    fun interface Result { fun done(error: String?) }

    /** UI thread: a 60-frame window of the shown shader at its current level. */
    fun interface Windows { fun onWindow(w: FrameStats.Window) }

    private val ui = Handler(Looper.getMainLooper())
    private var view: GLSurfaceView? = null
    private var target: SurfaceRenderTarget? = null
    private var renderer: ShaderRenderer? = null
    private var level = AdaptiveResolution.Level(initialStep, false)
    private var nextId = 0
    private var built: Result? = null
    private var ready: Runnable? = null
    private var windows: Windows? = null
    private var waitingId = -1
    private var paused = false
    private var odd = false
    /** Frames lost by the last step change asked by setLevel (path A hitch), -1 = not measured yet. */
    var lastHitch = -1
        private set
    private var hitchWanted = false
    var onHitch: ((lost: Int, from: String, to: String, gapMs: Double) -> Unit)? = null
    /** Called once at the next resize of the shown shader, then forgotten (dip through black). */
    var onResizedOnce: (() -> Unit)? = null

    override val stats: FrameStats? get() = renderer?.stats
    val current get() = level

    fun capture(done: (com.pocaille.mediaplayer.server.ScreenCapture.Background?) -> Unit) {
        val r = renderer
        if (r == null || paused) { done(null); return }
        r.capture { pixels -> ui.post { done(pixels) } }
        view?.requestRender()
    }

    private val listener = object : ShaderRenderer.Listener {
        override fun onBuilt(r: ShaderRenderer.Request, error: String?) {
            ui.post { if (r.id == waitingId) built?.done(error) }
        }
        override fun onReady(r: ShaderRenderer.Request) {
            ui.post { if (r.id == waitingId) ready?.run() }
        }
        override fun onWindow(r: ShaderRenderer.Request, w: FrameStats.Window, width: Int, height: Int, halfRate: Boolean) {
            ui.post {
                if (r.id == waitingId && width == level.step.width && height == level.step.height && halfRate == level.halfRate) windows?.onWindow(w)
            }
        }
        override fun onResized(r: ShaderRenderer.Request, from: String, to: String, lost: Int, gapMs: Double) {
            ui.post {
                if (r.id != waitingId) return@post
                val asked = hitchWanted
                hitchWanted = false
                Log.i(TAG, "resize $from -> $to: $lost frames lost (%.1f ms between two frames)%s".format(java.util.Locale.ROOT, gapMs,
                    if (asked) "" else ", during a transition"))
                if (asked) { lastHitch = lost; onHitch?.invoke(lost, from, to, gapMs) }
                onResizedOnce?.let { onResizedOnce = null; it() }
            }
        }
    }

    private val halfRateTick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!level.halfRate || paused || view == null) return
            odd = !odd
            if (odd) view?.requestRender()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun attach(host: ViewGroup) {
        val v = GLSurfaceView(ctx)
        v.setEGLContextClientVersion(2)
        v.preserveEGLContextOnPause = true
        val t = SurfaceRenderTarget(v, level.step)   // setFixedSize before the surface exists
        val r = ShaderRenderer(t, listener)
        v.setRenderer(r)
        v.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        host.addView(v, 0, FrameLayout.LayoutParams(-1, -1))
        view = v; target = t; renderer = r
    }

    override fun detach() {
        waitingId = -1; built = null; ready = null; windows = null
        Choreographer.getInstance().removeFrameCallback(halfRateTick)
        view?.let { it.onPause(); (it.parent as? ViewGroup)?.removeView(it) }
        view = null; target = null; renderer = null
    }

    override fun onSettings(old: Settings, new: Settings) {} // shader changes go through the controller

    override fun onPause() {
        paused = true
        Choreographer.getInstance().removeFrameCallback(halfRateTick)
        view?.onPause()
    }

    override fun onResume() {
        paused = false
        view?.onResume(); renderer?.onResumed()
        applyRate()
    }

    /** False during a fade: the frames are not measured (T2 loses 2 to 3 frames per fade). */
    fun setCounting(on: Boolean) { renderer?.counting = on }

    /** Fade amount drawn by the GL thread (0 = shader, 1 = black). */
    fun setBlack(v: Float) { renderer?.black = v }
    /** True once a shader frame is on screen: until then the black View must cover the empty surface. */
    val gpuFadeReady get() = renderer?.drawn == true

    /**
     * Compiles and shows `loaded` at `start`. built: after the compile; ready: two frames on screen;
     * windows: every 60-frame window measured at the current level, until the next play().
     */
    fun play(loaded: ShaderLibrary.Loaded, start: AdaptiveResolution.Level, filter: Filter, built: Result, ready: Runnable, windows: Windows) {
        val t = target ?: return
        val r = renderer ?: return
        this.built = built; this.ready = ready; this.windows = windows
        waitingId = ++nextId
        hitchWanted = false
        t.setFilter(filter)
        setLevelNow(start)
        r.request(ShaderRenderer.Request(waitingId, loaded.name, loaded.source, loaded.meta, loaded.scene?.create))
    }

    /** Level change while the shader is shown (adaptive resolution): its hitch is measured. */
    fun setLevel(l: AdaptiveResolution.Level) {
        if (l.step != level.step) hitchWanted = true
        setLevelNow(l)
    }

    private fun setLevelNow(l: AdaptiveResolution.Level) {
        val rateChanged = l.halfRate != level.halfRate
        level = l
        target?.setStep(l.step)
        renderer?.halfRate = l.halfRate
        if (rateChanged) applyRate()
    }

    private fun applyRate() {
        val v = view ?: return
        Choreographer.getInstance().removeFrameCallback(halfRateTick)
        if (level.halfRate) {
            v.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            if (!paused) Choreographer.getInstance().postFrameCallback(halfRateTick)
        } else {
            v.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
    }

    companion object { private const val TAG = "ShaderBackground" }
}
