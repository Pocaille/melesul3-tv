package com.pocaille.mediaplayer.render

/** One rung of the resolution ladder (PLAN.md 2 and 12): integer divisions of 1080p, biggest first. */
enum class ResolutionStep(val width: Int, val height: Int) {
    S960(960, 540), S640(640, 360), S480(480, 270), S320(320, 180);

    val id get() = "${width}x$height"

    /** The smaller (cheaper) of two steps. */
    fun min(o: ResolutionStep) = if (o.ordinal > ordinal) o else this

    companion object {
        val ladder = values().toList()
        fun of(id: String?): ResolutionStep? = values().firstOrNull { it.id == id }
    }
}

/** Upscale filter wished by a shader (fiche .json); path A keeps the one of the hardware scaler. */
enum class Filter {
    NEAREST, LINEAR;

    val id get() = name.lowercase()

    companion object {
        fun of(s: String?): Filter? = values().firstOrNull { it.id == s }
    }
}

/** Fiche .json of a shader (PLAN.md 4.4, 8.2). No parameter, no preset: values live in the shader. */
data class ShaderMeta(
    val title: String,
    val loopSeconds: Float = DEFAULT_LOOP_SECONDS,
    val filter: Filter = Filter.LINEAR,
    val maxStep: ResolutionStep = ResolutionStep.S960,
) {
    companion object {
        const val DEFAULT_LOOP_SECONDS = 60f
        val LOOP_SECONDS = 1f..600f
        const val MAX_TITLE = 80
    }
}

/**
 * iTime / iPhase of a loop, computed in fp64 / Long on the CPU (PLAN.md 5.1): the shader only gets
 * values between 0 and the loop length, so fp16 never meets a big number.
 */
object LoopClock {
    /** Time inside the loop, in seconds, 0 <= t < loopSeconds. */
    fun time(elapsedNs: Long, loopSeconds: Float): Double {
        val loopNs = loopNs(loopSeconds)
        val e = if (elapsedNs < 0) 0L else elapsedNs
        return (e % loopNs) / 1e9
    }

    /** 0 <= phase < 1 over the loop (phase 0 = phase 1: motions use whole cycles of it). */
    fun phase(elapsedNs: Long, loopSeconds: Float): Double {
        val loopNs = loopNs(loopSeconds)
        val e = if (elapsedNs < 0) 0L else elapsedNs
        return ((e % loopNs).toDouble() / loopNs).coerceIn(0.0, ONE_BELOW)
    }

    private fun loopNs(loopSeconds: Float): Long {
        val s = if (loopSeconds.isFinite() && loopSeconds >= ShaderMeta.LOOP_SECONDS.start) loopSeconds else ShaderMeta.DEFAULT_LOOP_SECONDS
        return (s.toDouble() * 1e9).toLong()
    }

    private const val ONE_BELOW = 1.0 - 1e-9
}
