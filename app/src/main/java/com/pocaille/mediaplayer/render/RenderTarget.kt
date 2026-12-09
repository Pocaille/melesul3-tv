package com.pocaille.mediaplayer.render

import android.opengl.GLES20
import android.os.Handler
import android.os.Looper
import android.view.SurfaceView
import com.pocaille.mediaplayer.core.Log

/**
 * Where the shader draws (PLAN.md 4.2). Path A or B behind the same interface so that T3 (adaptive
 * resolution) can change step while running without rebuilding the background.
 * setStep / setFilter: UI thread. begin / endAndPresent: GL thread, around each frame.
 */
interface RenderTarget {
    val step: ResolutionStep
    fun setStep(step: ResolutionStep)
    fun setFilter(filter: Filter)
    /** Called with the real size of the surface (it may lag behind setStep until the resize is done). */
    fun begin(surfaceWidth: Int, surfaceHeight: Int)
    fun endAndPresent()
    /** True once the surface has the size of the asked step. */
    fun matches(surfaceWidth: Int, surfaceHeight: Int): Boolean
}

/**
 * Path A, chosen at T0: the GL surface itself is small (SurfaceHolder.setFixedSize), the display hardware
 * scales it to 1080p at no GPU cost. A step change resizes the surface: GLSurfaceView keeps its EGL
 * context and the programs, only the window surface is recreated (one short hitch, done in the black).
 * The filter of the hardware scaler is imposed: setFilter is recorded only (sharp pixels would need a 2x
 * nearest pre-upscale in GL, HWTEST.md "Decision" 1; left for T3 after a look at the TV).
 */
class SurfaceRenderTarget(private val view: SurfaceView, initial: ResolutionStep) : RenderTarget {
    private val ui = Handler(Looper.getMainLooper())

    @Volatile
    override var step: ResolutionStep = initial
        private set
    @Volatile
    var filter: Filter = Filter.LINEAR
        private set
    private var filterNoted = false

    init { view.holder.setFixedSize(initial.width, initial.height) }

    override fun setStep(step: ResolutionStep) {
        if (step == this.step) return
        this.step = step
        Log.i(TAG, "step ${step.id} (hardware scaler)")
        ui.post { view.holder.setFixedSize(step.width, step.height) }
    }

    override fun setFilter(filter: Filter) {
        this.filter = filter
        if (filter == Filter.NEAREST && !filterNoted) {
            filterNoted = true
            Log.i(TAG, "filter nearest asked: path A keeps the filter of the hardware scaler")
        }
    }

    override fun begin(surfaceWidth: Int, surfaceHeight: Int) {
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
    }

    override fun endAndPresent() {} // GLSurfaceView swaps the buffers after onDrawFrame

    override fun matches(surfaceWidth: Int, surfaceHeight: Int) = surfaceWidth == step.width && surfaceHeight == step.height

    companion object { private const val TAG = "RenderTarget" }
}
