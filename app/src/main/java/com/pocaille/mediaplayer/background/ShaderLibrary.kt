package com.pocaille.mediaplayer.background

import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.background.scenes.SceneDef
import com.pocaille.mediaplayer.background.scenes.Scenes
import com.pocaille.mediaplayer.render.Filter
import com.pocaille.mediaplayer.render.PerfCache
import com.pocaille.mediaplayer.render.ResolutionStep
import com.pocaille.mediaplayer.render.ShaderMeta
import com.pocaille.mediaplayer.settings.SettingsJson
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/**
 * The `.frag` shaders the player knows: built-in ones (APK assets/shaders/) and those of
 * /sdcard/MediaPlayer/shaders/ (a file of the box hides the built-in shader of the same name), plus the
 * geometry scenes of the app, listed as `<id>.scene` (built-in only, T11).
 * Each comes with its fiche `.json` (optional: title, loopSeconds, filter, maxStep) and the last
 * compile error seen on the box, kept in memory and appended to logs/shaders.log.
 * scan() and load() read files: io thread only.
 */
class ShaderLibrary(
    private val storage: Storage,
    private val builtinNames: () -> List<String>,
    private val io: Executor,
    private val uptimeMs: () -> Long,
    /** Geometry scenes listed with the shaders as `<id>.scene` (T11). */
    private val scenes: List<SceneDef> = Scenes.all,
) {
    data class Entry(val name: String, val origin: Storage.Origin, val meta: ShaderMeta, val error: String?)

    /** source == null and scene == null: the file is missing (the test pattern is shown). */
    data class Loaded(val name: String, val source: String?, val origin: Storage.Origin?, val meta: ShaderMeta, val scene: SceneDef? = null) {
        val playable get() = source != null || scene != null
        /** Key of perf.json: the source of a .frag, the version of a scene. */
        val signature get() = scene?.let { PerfCache.signature(it.signatureText) } ?: source?.let(PerfCache::signature)
    }

    private val errors = ConcurrentHashMap<String, String>()

    @Volatile
    var entries: List<Entry> = emptyList()
        private set

    val logFile get() = File(storage.logsDir, "shaders.log")

    /** Sorted list (case-insensitive file name) of every shader, built-in and of the box. */
    fun scan(): List<Entry> {
        val names = (builtinNames().filter { it.endsWith(".frag") } + storage.userShaderNames()).toSortedSet(String.CASE_INSENSITIVE_ORDER)
        val frags = names.mapNotNull { n ->
            val src = storage.findShader(n) ?: return@mapNotNull null
            Entry(n, src.origin, readMeta(src), errors[n])
        }
        val list = (frags + scenes.map { Entry(it.fileName, Storage.Origin.BUILTIN, it.meta, errors[it.fileName]) })
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        entries = list
        Log.i(TAG, "${list.size} shaders: " + list.joinToString(" ") { it.name + if (it.origin == Storage.Origin.USER) "(box)" else "" })
        return list
    }

    fun load(name: String): Loaded {
        scenes.firstOrNull { it.fileName == name }?.let { return Loaded(name, null, Storage.Origin.BUILTIN, it.meta, it) }
        val src = storage.findShader(name)
        if (src == null) {
            Log.w(TAG, "shader \"$name\" not found")
            return Loaded(name, null, null, ShaderMeta(title(name)))
        }
        return Loaded(name, src.text, src.origin, readMeta(src))
    }

    fun error(name: String): String? = errors[name]

    /** Result of a build on the box (any thread): error kept per shader, journal written on the io thread. */
    fun recordResult(name: String, error: String?) {
        if (error == null) { errors.remove(name); return }
        val firstTime = errors.put(name, error) != error
        Log.e(TAG, "shader $name failed: $error")
        if (firstTime) io.execute { journal(name, error) }
    }

    private fun readMeta(src: Storage.ShaderSource): ShaderMeta {
        val text = try { storage.shaderSheet(src) } catch (e: Exception) { null }
        val (meta, problems) = parseMeta(src.name, text)
        problems.forEach { Log.w(TAG, "${src.name.removeSuffix(".frag")}.json: $it") }
        return meta
    }

    private fun journal(name: String, error: String) {
        try {
            val f = logFile
            if (f.length() > MAX_LOG_BYTES) f.renameTo(File(f.parentFile, "shaders.log.1"))
            f.appendText("[uptime %.1f s] %s: %s\n".format(Locale.ROOT, uptimeMs() / 1000.0, name, error.replace("\n", "\n    ")))
        } catch (e: Exception) {
            Log.w(TAG, "cannot write ${logFile}", e)
        }
    }

    companion object {
        private const val TAG = "ShaderLibrary"
        const val MAX_LOG_BYTES = 256 * 1024L

        fun title(fileName: String) = fileName.removeSuffix(".frag")

        /**
         * Fiche `.json` -> meta, field by field: absent sheet = defaults, broken JSON = defaults + a problem,
         * a wrong field falls back to its default alone, unknown fields are ignored.
         * Defaults: title = file name without .frag, loop 60 s, filter linear, maxStep 960x540.
         */
        fun parseMeta(fileName: String, text: String?): Pair<ShaderMeta, List<String>> {
            val d = ShaderMeta(title(fileName))
            if (text == null) return d to emptyList()
            val problems = mutableListOf<String>()
            val root = try {
                SettingsJson.parse(text)
            } catch (e: Exception) {
                return d to listOf("unreadable (${e.message}), defaults used")
            }
            if (root !is Map<*, *>) return d to listOf("not a JSON object, defaults used")

            val title = when (val v = root["title"]) {
                null -> d.title
                is String -> v.trim().take(ShaderMeta.MAX_TITLE).ifEmpty { d.title }
                else -> { problems += "title: not a string"; d.title }
            }
            val loop = when (val v = root["loopSeconds"]) {
                null -> d.loopSeconds
                is Number -> {
                    val f = v.toFloat()
                    if (!f.isFinite()) { problems += "loopSeconds: not a number"; d.loopSeconds }
                    else f.coerceIn(ShaderMeta.LOOP_SECONDS).also { if (it != f) problems += "loopSeconds: $f clamped to $it" }
                }
                else -> { problems += "loopSeconds: not a number"; d.loopSeconds }
            }
            val filter = when (val v = root["filter"]) {
                null -> d.filter
                else -> Filter.of(v as? String) ?: run { problems += "filter: \"$v\" is not nearest or linear"; d.filter }
            }
            val step = when (val v = root["maxStep"]) {
                null -> d.maxStep
                else -> ResolutionStep.of(v as? String) ?: run {
                    problems += "maxStep: \"$v\" is not one of ${ResolutionStep.ladder.joinToString { it.id }}"; d.maxStep
                }
            }
            return ShaderMeta(title, loop, filter, step) to problems
        }
    }
}
