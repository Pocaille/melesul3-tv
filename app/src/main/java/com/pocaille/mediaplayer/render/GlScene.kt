package com.pocaille.mediaplayer.render

/**
 * A background drawn as geometry (points, lines) by Kotlin code built into the app (PLAN.md 4.4, type
 * `scene`, T11), instead of a full-screen `.frag`. It lives in the same GLSurfaceView as the shaders
 * (same steps, adaptive resolution, stats, capture and bench). Positions are computed on the CPU in
 * fp64 from the loop phase, so fp16 never meets a big number and phase 0 = phase 1.
 * GL thread only (the bench thread for ShaderBench).
 */
interface GlScene {
    /** Compiles programs and buffers; null = ready, else the error (the test pattern is drawn). */
    fun build(): String?
    /** Draws one frame into the bound target (w x h pixels) at `phase` (0 <= phase < 1 over the loop). */
    fun draw(w: Int, h: Int, phase: Double)
    /** Frees the GL objects (never called after a context loss: they are gone already). */
    fun release()
}
