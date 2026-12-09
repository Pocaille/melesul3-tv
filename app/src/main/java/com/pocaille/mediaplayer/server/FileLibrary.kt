package com.pocaille.mediaplayer.server

import com.pocaille.mediaplayer.background.ShaderLibrary
import com.pocaille.mediaplayer.background.scenes.Scenes
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.PerfCache
import java.io.File
import java.io.InputStream
import java.util.Locale

/** Expensive discovery happens at boot, reload and mutations, never on GET state/library.
 * Only immutable catalog rows are published. Live compile errors and perf classes are joined in RAM. */
class FileLibrary(
    private val uploads: Uploads,
    private val shaders: ShaderLibrary,
    private val perf: PerfCache,
    private val assetNames: (String) -> List<String>,
    private val asset: (String) -> InputStream?,
    private val videoMetadata: (File) -> Map<String, Any?> = { emptyMap() },
) {
    @Volatile private var rows: Map<String, List<Map<String, Any?>>> = Uploads.kinds.keys.associateWith { emptyList() }
    private val videoCache = HashMap<String, Pair<Pair<Long, Long>, Map<String, Any?>>>()

    @Synchronized fun refresh() {
        val entries = shaders.scan().associateBy { it.name }
        val result = LinkedHashMap<String, List<Map<String, Any?>>>()
        for (kind in Uploads.kinds.keys) {
            val dir = File(uploads.root, kind)
            val builtin = assetNames(kind).filter { allowed(kind, it) }.toSet()
            val user = dir.takeIf { it.canonicalFile.parentFile == uploads.root.canonicalFile }?.listFiles()?.filter { it.isFile && allowed(kind, it.name) && it.canonicalFile.parentFile == dir.canonicalFile }
                ?.associateBy { it.name }.orEmpty()
            result[kind] = (builtin + user.keys).sortedWith(String.CASE_INSENSITIVE_ORDER).map { name ->
                val file = user[name]
                val e = if (kind == "shaders") entries[name] else null
                val sig = if (e != null) shaders.load(name).signature else null
                val row = linkedMapOf<String, Any?>("name" to name, "title" to (e?.meta?.title ?: name.substringBeforeLast('.')),
                    "origin" to if (file == null) "builtin" else "user", "size" to (file?.length() ?: asset("$kind/$name")?.use { it.available().toLong() } ?: 0L),
                    "deletable" to (file != null), "downloadable" to true)
                if (e != null) {
                    row["signature"] = sig
                    row["maxStep"] = e.meta.maxStep.id; row["filter"] = e.meta.filter.id; row["loopSeconds"] = e.meta.loopSeconds
                }
                if (kind == "videos" && file != null) {
                    val key = file.length() to file.lastModified()
                    val meta = videoCache[name]?.takeIf { it.first == key }?.second ?: videoMetadata(file).also { videoCache[name] = key to it }
                    row["video"] = meta
                }
                row
            }
        }
        // Geometry scenes (T11): built into the app, listed with the shaders, neither uploaded nor deleted.
        result["shaders"] = (result["shaders"].orEmpty() + entries.values.filter { Scenes.isScene(it.name) }.map { e ->
            linkedMapOf<String, Any?>("name" to e.name, "title" to e.meta.title, "origin" to "builtin", "size" to null,
                "deletable" to false, "downloadable" to false, "type" to "scene", "signature" to shaders.load(e.name).signature,
                "maxStep" to e.meta.maxStep.id, "filter" to e.meta.filter.id, "loopSeconds" to e.meta.loopSeconds)
        }).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it["name"] as String })
        result["fonts"] = result["fonts"].orEmpty() + listOf("pixel", "mono", "bold", "default", "serif").map {
            mapOf("name" to "builtin:$it", "title" to "System $it", "origin" to "builtin", "size" to null, "deletable" to false, "downloadable" to false)
        }
        rows = result
    }

    fun snapshot(): Map<String, List<Map<String, Any?>>> {
        val catalog = rows
        val measured = perf.snapshot()
        return catalog + ("shaders" to catalog["shaders"].orEmpty().map { row ->
            val name = row["name"] as String
            val m = measured[name]?.takeIf { it.sig == row["signature"] }
            (row - "signature") + mapOf("class" to m?.perfClass?.id, "error" to shaders.error(name))
        })
    }

    fun builtin(kind: String, name: String): Boolean = rows[kind].orEmpty().any { it["name"] == name && it["origin"] == "builtin" }

    fun changed(kind: String, name: String) {
        if (kind == "shaders" && name.endsWith(".frag")) shaders.recordResult(name, null)
        refresh()
    }

    fun download(kind: String, name: String): Response {
        val file = uploads.file(kind, name)
        Uploads.validateExtension(kind, name)
        val mime = mime(name)
        if (file.isFile) return Response(200, mime, file.length()) { file.inputStream() }
        if (builtin(kind, name)) {
            val size = rows[kind].orEmpty().first { it["name"] == name }["size"] as? Long ?: 0L
            return Response(200, mime, size) { asset("$kind/$name") ?: throw HttpError(404, "Asset not found") }
        }
        throw HttpError(404, "File not found")
    }

    private fun allowed(kind: String, name: String): Boolean = try {
        com.pocaille.mediaplayer.settings.Defaults.isFileName(name) && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in Uploads.kind(kind).extensions
    } catch (e: Exception) { false }

    companion object {
        fun mime(name: String): String = when (name.substringAfterLast('.').lowercase(Locale.ROOT)) {
            "png" -> "image/png"; "mp4" -> "video/mp4"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"; "webm" -> "video/webm"
            "json" -> "application/json; charset=utf-8"; "frag", "txt" -> "text/plain; charset=utf-8"
            "ttf" -> "font/ttf"; "otf" -> "font/otf"; "html" -> "text/html; charset=utf-8"; "js" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"; else -> "application/octet-stream"
        }
    }
}
