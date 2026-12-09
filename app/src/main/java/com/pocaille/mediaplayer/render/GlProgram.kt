package com.pocaille.mediaplayer.render

import android.opengl.GLES20

/**
 * One linked GLSL ES 1.00 program (GLES 2.0, Mali-450) for a `.frag` of the player.
 *
 * Shader contract (PLAN.md 8.2), Shadertoy style: `void mainImage(out vec4 fragColor, in vec2 fragCoord)`.
 * Uniforms given to every shader: iResolution (vec3), iTime (seconds inside the loop), iPhase (0 to 1 over
 * the loop, computed in Kotlin), iFrame (float, wraps at 4096), iNoise (sampler2D, 64x64 RGBA noise made by
 * the app, repeat + linear). A shader with its own `void main()` is used as it is (same uniform names).
 * Mali-450: the whole fragment shader runs in fp16 (highp ignored, T0): motions go through iPhase.
 * GL thread only.
 */
class GlProgram private constructor(val id: Int) {
    val uRes = GLES20.glGetUniformLocation(id, "iResolution")
    val uTime = GLES20.glGetUniformLocation(id, "iTime")
    val uPhase = GLES20.glGetUniformLocation(id, "iPhase")
    val uFrame = GLES20.glGetUniformLocation(id, "iFrame")
    val uNoise = GLES20.glGetUniformLocation(id, "iNoise")

    fun use() = GLES20.glUseProgram(id)
    fun release() = GLES20.glDeleteProgram(id)

    /** Sets the uniforms of the contract and draws the full-screen quad into the bound target. */
    fun draw(w: Int, h: Int, time: Float, phase: Float, frame: Int, noiseTex: Int, quad: java.nio.FloatBuffer) {
        use()
        if (uRes >= 0) GLES20.glUniform3f(uRes, w.toFloat(), h.toFloat(), 1f)
        if (uTime >= 0) GLES20.glUniform1f(uTime, time)
        if (uPhase >= 0) GLES20.glUniform1f(uPhase, phase)
        if (uFrame >= 0) GLES20.glUniform1f(uFrame, frame.toFloat())
        if (uNoise >= 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseTex)
            GLES20.glUniform1i(uNoise, 0)
        }
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    /** program != null, or the compile / link log (lines numbered as in the user's .frag). */
    class Built(val program: GlProgram?, val error: String?)

    companion object {
        const val VERTEX = "attribute vec2 aPos;\nvoid main(){ gl_Position = vec4(aPos, 0.0, 1.0); }\n"

        const val HEADER = "precision mediump float;\n" +
            "uniform vec3 iResolution;\n" +
            "uniform float iTime;\n" +
            "uniform float iPhase;\n" +
            "uniform float iFrame;\n" +
            "uniform sampler2D iNoise;\n"
        val HEADER_LINES = HEADER.count { it == '\n' }

        const val FOOTER = "\nvoid main(){ vec4 c = vec4(0.0, 0.0, 0.0, 1.0); mainImage(c, gl_FragCoord.xy); " +
            "gl_FragColor = vec4(c.rgb, 1.0); }\n"

        /**
         * Built-in test pattern shown when a shader is missing or does not compile: 7 colour bars and a
         * white bar sweeping the bottom band (never a frozen screen). fp16-safe, no hash, no equality.
         */
        const val FALLBACK = """
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = p / iResolution.xy;
    float i = floor(uv.x * 7.0);
    vec3 bars = 0.75 * vec3(step(fract(i * 0.25), 0.3), 1.0 - step(3.5, i), step(fract(i * 0.5), 0.25));
    float sweep = 1.0 - step(0.02, abs(uv.x - fract(iPhase * 6.0)));
    float checker = step(0.5, fract(floor(p.x / 8.0) * 0.5 + floor(p.y / 8.0) * 0.5));
    vec3 low = vec3(0.08 + 0.1 * checker) + vec3(sweep);
    o = vec4(mix(low, bars, step(0.3, uv.y)), 1.0);
}"""

        private val MAIN = Regex("""void\s+main\s*\(""")
        private val LINE_REF = Regex("""\b0:(\d+)""")

        /** Full fragment source of a user .frag, and the number of lines added before it. */
        fun wrap(src: String): Pair<String, Int> =
            if (MAIN.containsMatchIn(src)) src to 0 else (HEADER + src + FOOTER) to HEADER_LINES

        /** Driver log with "0:<line>" renumbered as lines of the user's file. */
        fun renumber(log: String, offset: Int): String =
            if (offset == 0) log.trim()
            else LINE_REF.replace(log.trim()) { m -> "0:${(m.groupValues[1].toInt() - offset).coerceAtLeast(1)}" }

        fun build(userSource: String): Built {
            val (body, offset) = wrap(userSource)
            val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
            if (vs.second != null) return Built(null, "vertex shader: ${vs.second}")
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, body)
            if (fs.second != null) { GLES20.glDeleteShader(vs.first); return Built(null, renumber(fs.second!!, offset)) }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs.first); GLES20.glAttachShader(p, fs.first)
            GLES20.glBindAttribLocation(p, 0, "aPos")
            GLES20.glLinkProgram(p)
            GLES20.glDeleteShader(vs.first); GLES20.glDeleteShader(fs.first) // freed with the program
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                return Built(null, "link: " + renumber(log.ifBlank { "failed" }, offset))
            }
            return Built(GlProgram(p), null)
        }

        /**
         * Raw GLSL ES 1.00 pair of a scene (GlScene), attributes bound to 0, 1, 2… in the given order.
         * Program id, or 0 and the compile / link log.
         */
        fun link(vertex: String, fragment: String, attributes: List<String>): Pair<Int, String?> {
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
            if (vs.second != null) return 0 to "vertex shader: ${vs.second}"
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
            if (fs.second != null) { GLES20.glDeleteShader(vs.first); return 0 to "fragment shader: ${fs.second}" }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, vs.first); GLES20.glAttachShader(p, fs.first)
            attributes.forEachIndexed { i, a -> GLES20.glBindAttribLocation(p, i, a) }
            GLES20.glLinkProgram(p)
            GLES20.glDeleteShader(vs.first); GLES20.glDeleteShader(fs.first)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                return 0 to "link: " + log.ifBlank { "failed" }.trim()
            }
            return p to null
        }

        private fun compile(type: Int, src: String): Pair<Int, String?> {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] != 0) return s to null
            val log = GLES20.glGetShaderInfoLog(s).ifBlank { "compile failed (no log)" }
            GLES20.glDeleteShader(s)
            return 0 to log
        }
    }
}
