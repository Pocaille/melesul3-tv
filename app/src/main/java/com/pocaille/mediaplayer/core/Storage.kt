package com.pocaille.mediaplayer.core

import com.pocaille.mediaplayer.settings.Defaults
import java.io.File
import java.io.InputStream

/**
 * Folders of the box (PLAN.md 4.10), internal storage only (no USB key lookup any more):
 *   <root>/settings.json settings.bak perf.json
 *   shaders/ videos/ images/ texts/ fonts/ logs/
 * Built-in shaders live in the APK assets (assets/shaders/), always there for the safe mode.
 * A missing or unreadable file always leads back to the built-in default shader.
 * All methods do file I/O: call them from the io thread.
 */
class Storage(val root: File, private val assets: AssetSource) {

    /** Read access to the APK assets; App passes the Android AssetManager, tests a map. */
    fun interface AssetSource {
        /** null if the asset does not exist. */
        fun open(path: String): InputStream?
    }

    enum class Origin { USER, BUILTIN, EMBEDDED }

    data class ShaderSource(val name: String, val text: String, val origin: Origin)

    val shadersDir = File(root, "shaders")
    val videosDir = File(root, "videos")
    val imagesDir = File(root, "images")
    val textsDir = File(root, "texts")
    val fontsDir = File(root, "fonts")
    val logsDir = File(root, "logs")

    /** Creates the missing folders. False if one could not be created (storage permission missing?). */
    fun ensureDirs(): Boolean {
        var ok = true
        for (d in listOf(root, shadersDir, videosDir, imagesDir, textsDir, fontsDir, logsDir)) {
            if (!d.isDirectory && !d.mkdirs()) {
                Log.e(TAG, "cannot create $d")
                ok = false
            }
        }
        return ok
    }

    /** shaders/<name> of the box, else the built-in shader of that name, else the default shader. */
    fun shader(name: String): ShaderSource = findShader(name) ?: run {
        Log.w(TAG, "shader \"$name\" not found, default shader used")
        defaultShader()
    }

    /** shaders/<name> of the box, else the built-in shader of that name; null if neither exists. */
    fun findShader(name: String): ShaderSource? {
        if (!Defaults.isFileName(name)) return null
        readUser(File(shadersDir, name))?.let { return ShaderSource(name, it, Origin.USER) }
        readAsset("shaders/$name")?.let { return ShaderSource(name, it, Origin.BUILTIN) }
        return null
    }

    /** Fiche `<base>.json` next to a shader, from the same place as the shader; null if absent. */
    fun shaderSheet(src: ShaderSource): String? {
        val sheet = src.name.removeSuffix(".frag") + ".json"
        return when (src.origin) {
            Origin.USER -> readUser(File(shadersDir, sheet))
            Origin.BUILTIN -> readAsset("shaders/$sheet")
            Origin.EMBEDDED -> null
        }
    }

    /** Names of the .frag files in shaders/ of the box. */
    fun userShaderNames(): List<String> =
        shadersDir.list()?.filter { it.endsWith(".frag") && Defaults.isFileName(it) }.orEmpty()

    /** Built-in default shader; the copy compiled into the code if even the asset is gone. */
    fun defaultShader(): ShaderSource =
        readAsset("shaders/${Defaults.DEFAULT_SHADER}")?.let { ShaderSource(Defaults.DEFAULT_SHADER, it, Origin.BUILTIN) }
            ?: ShaderSource(Defaults.DEFAULT_SHADER, EMBEDDED_DEFAULT, Origin.EMBEDDED)

    /** videos/<name> if it is a readable, non-empty file. */
    fun video(name: String): File? =
        File(videosDir, name).takeIf { Defaults.isFileName(name) && it.isFile && it.canRead() && it.length() > 0 }

    private fun readUser(f: File): String? = try {
        if (f.isFile && f.length() in 1..MAX_SHADER_BYTES) f.readText().takeIf { it.isNotBlank() } else null
    } catch (e: Exception) {
        Log.w(TAG, "cannot read $f", e)
        null
    }

    private fun readAsset(path: String): String? = try {
        assets.open(path)?.use { s ->
            s.readBytes().takeIf { it.size in 1..MAX_SHADER_BYTES }?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
        }
    } catch (e: Exception) {
        null
    }

    companion object {
        private const val TAG = "Storage"
        const val MAX_SHADER_BYTES = 64 * 1024L

        /** Last resort if assets/shaders/default.frag is missing: fp16-safe, phase-driven. */
        const val EMBEDDED_DEFAULT = """
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = p / iResolution.xy;
    float a = iPhase * 6.2831853;
    float s = 0.5 + 0.5 * sin(uv.x * 12.0 + a + sin(uv.y * 6.0 - a));
    o = vec4(s * uv.y, s * 0.3, s * (1.0 - uv.y), 1.0);
}"""
    }
}
