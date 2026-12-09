package com.pocaille.mediaplayer.render

import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.settings.SettingsJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32

/**
 * /sdcard/MediaPlayer/perf.json (PLAN.md 4.3): per shader, the level that holds (step, 30 fps or not), its
 * class and the wait before the next trial, read at launch so that a shader starts at the right step.
 * An entry is tied to the content of the shader (signature = CRC32 + length of its text, the same for a
 * built-in shader and a file of the box): a changed file starts again from the top. Never uses the date
 * (the box starts in 2018). Written atomically (temp file + rename), at most once per minute.
 * load() and the writes: io thread (writes go through `schedule`, which must run on it).
 * get() / put(): any thread.
 */
class PerfCache(
    val file: File,
    private val uptimeMs: () -> Long,
    private val schedule: (delayMs: Long, task: Runnable) -> Unit,
) {
    data class Entry(val sig: String, val step: ResolutionStep, val halfRate: Boolean, val perfClass: PerfClass, val waitSec: Double) {
        val level get() = AdaptiveResolution.Level(step, halfRate)
    }

    enum class LoadResult { OK, ABSENT, UNREADABLE }

    private val lock = Any()
    // Copy on mutation: state/library polling reads an immutable snapshot without taking the GL lock.
    @Volatile private var entries: Map<String, Entry> = emptyMap()
    private var dirty = false
    private var scheduled = false
    private var lastWriteMs = NEVER
    private val tmp = File(file.parentFile, file.name + ".tmp")

    /** Number of writes done (tests, log). */
    @Volatile var writes = 0
        private set

    fun load(): LoadResult {
        val text = try {
            if (!file.isFile) null else if (file.length() > MAX_BYTES) throw IOException("bigger than $MAX_BYTES bytes") else file.readText()
        } catch (e: Exception) {
            Log.w(TAG, "${file.name} unreadable: ${e.message}, starting empty")
            return LoadResult.UNREADABLE
        }
        if (text == null) { Log.i(TAG, "${file.name} absent, starting empty"); return LoadResult.ABSENT }
        val (map, problems) = decode(text)
        problems.forEach { Log.w(TAG, "${file.name}: $it") }
        synchronized(lock) { entries = map.toMap() }
        Log.i(TAG, "${file.name}: ${map.size} shaders " + map.entries.joinToString(" ") { "${it.key}=${it.value.level.id}" })
        return if (map.isEmpty() && problems.isNotEmpty()) LoadResult.UNREADABLE else LoadResult.OK
    }

    /** The entry of `name` if it was measured on this very content; a stale entry is dropped. */
    fun get(name: String, sig: String): Entry? = synchronized(lock) {
        val e = entries[name] ?: return null
        if (e.sig == sig) return e
        entries = entries - name; markDirty()
        Log.i(TAG, "$name changed since it was measured: starting again from the top")
        null
    }

    fun put(name: String, e: Entry) = synchronized(lock) {
        if (entries[name] == e) return
        entries = entries + (name to e)
        markDirty()
    }

    fun snapshot(): Map<String, Entry> = entries

    private fun markDirty() {
        dirty = true
        if (scheduled) return
        scheduled = true
        val now = uptimeMs()
        val delay = if (lastWriteMs == NEVER) COALESCE_MS else maxOf(COALESCE_MS, lastWriteMs + MIN_INTERVAL_MS - now)
        schedule(delay, Runnable { writeIfDirty() })
    }

    private fun writeIfDirty() {
        val text = synchronized(lock) {
            scheduled = false
            if (!dirty) return
            dirty = false
            lastWriteMs = uptimeMs()
            encode(entries)
        }
        try {
            file.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
            FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(file)) throw IOException("cannot rename $tmp")
            writes++
            Log.i(TAG, "${file.name} saved")
        } catch (e: Exception) {
            Log.w(TAG, "${file.name} not saved: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "PerfCache"
        const val SCHEMA = 1
        const val MIN_INTERVAL_MS = 60_000L
        const val COALESCE_MS = 2_000L
        const val MAX_BYTES = 256 * 1024L
        private const val NEVER = Long.MIN_VALUE

        /** Content signature of a shader text: CRC32 and byte length, hex. */
        fun signature(source: String): String {
            val b = source.toByteArray()
            val c = CRC32().apply { update(b) }
            return "%08x-%d".format(c.value, b.size)
        }

        fun encode(m: Map<String, Entry>): String = SettingsJson.write(linkedMapOf(
            "schema" to SCHEMA,
            "shaders" to m.entries.associateTo(LinkedHashMap()) { (k, e) ->
                k to linkedMapOf("sig" to e.sig, "step" to e.step.id, "fps" to if (e.halfRate) 30 else 60,
                    "class" to e.perfClass.id, "waitSec" to e.waitSec.toInt())
            },
        ))

        /** Entries of a perf.json text, each checked on its own (a bad entry is skipped, the others kept). */
        fun decode(text: String): Pair<Map<String, Entry>, List<String>> {
            val root = try { SettingsJson.parse(text) } catch (e: Exception) { return emptyMap<String, Entry>() to listOf("unreadable (${e.message}), starting empty") }
            val shaders = (root as? Map<*, *>)?.get("shaders") as? Map<*, *> ?: return emptyMap<String, Entry>() to listOf("no \"shaders\" object, starting empty")
            val out = LinkedHashMap<String, Entry>()
            val problems = mutableListOf<String>()
            for ((k, v) in shaders) {
                val o = v as? Map<*, *>
                val sig = o?.get("sig") as? String
                val step = ResolutionStep.of(o?.get("step") as? String)
                val fps = (o?.get("fps") as? Number)?.toInt() ?: 60
                val cls = PerfClass.of(o?.get("class") as? String)
                val wait = (o?.get("waitSec") as? Number)?.toDouble() ?: AdaptiveResolution.BASE_WAIT_SEC
                if (k !is String || sig == null || step == null || cls == null || (fps != 30 && fps != 60)) {
                    problems += "entry $k skipped (bad fields)"; continue
                }
                out[k] = Entry(sig, step, fps == 30, cls, wait.coerceIn(AdaptiveResolution.BASE_WAIT_SEC, AdaptiveResolution.MAX_WAIT_SEC))
            }
            return out to problems
        }
    }
}
