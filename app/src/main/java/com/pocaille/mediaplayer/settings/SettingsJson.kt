package com.pocaille.mediaplayer.settings

import com.pocaille.mediaplayer.settings.Settings.PlaylistItem

/**
 * settings.json <-> Settings, in pure Kotlin (no org.json: the JVM unit tests run without Android).
 *
 * decode() never fails on a JSON object: each field is checked on its own. Missing field = default,
 * wrong type or bad value = default, number out of bounds = clamped, unknown field = ignored.
 * Every correction is listed in Decoded.problems (logged by SettingsStore).
 */
object SettingsJson {

    class JsonException(msg: String) : Exception(msg)

    data class Decoded(val settings: Settings, val problems: List<String>)

    // ------------------------------------------------------------------ Settings <-> tree

    fun decode(text: String): Decoded {
        val root = parse(text) as? Map<*, *> ?: throw JsonException("root is not an object")
        return decode(root)
    }

    fun decode(root: Map<*, *>, defaults: Settings = Defaults.settings): Decoded {
        val p = mutableListOf<String>()
        val d = defaults
        val r = Fields("", root, p)

        val out = r.obj("output")
        val bg = r.obj("background")
        val sh = bg.obj("shader")
        val vi = bg.obj("video")
        val pl = bg.obj("playlist")
        val rd = r.obj("render")
        val tx = r.obj("text")
        val im = r.obj("image")

        var render = Settings.Render(
            adaptive = rd.bool("adaptive", d.render.adaptive),
            maxStep = rd.choice("maxStep", d.render.maxStep, Defaults.STEPS),
            minStep = rd.choice("minStep", d.render.minStep, Defaults.STEPS),
            filter = rd.choice("filter", d.render.filter, Defaults.FILTERS),
        )
        // STEPS is sorted biggest first: the floor cannot be above the ceiling.
        if (Defaults.STEPS.indexOf(render.minStep) < Defaults.STEPS.indexOf(render.maxStep)) {
            p += "render.minStep: ${render.minStep} is above maxStep ${render.maxStep}, set to maxStep"
            render = render.copy(minStep = render.maxStep)
        }

        val s = Settings(
            schema = Defaults.SCHEMA,
            menuCode = r.string("menuCode", d.menuCode, Defaults::isMenuCode),
            output = Settings.Output(
                profile = out.choice("profile", d.output.profile, Defaults.PROFILES),
                safeMarginPct = out.pct2("safeMarginPct", d.output.safeMarginPct, Defaults.SAFE_MARGIN_PCT),
            ),
            background = Settings.Background(
                mode = bg.choice("mode", d.background.mode, Defaults.BACKGROUND_MODES),
                shader = Settings.ShaderRef(sh.string("file", d.background.shader.file, Defaults::isFileName)),
                video = Settings.VideoRef(
                    file = vi.string("file", d.background.video.file, Defaults::isFileName),
                    volume = vi.float("volume", d.background.video.volume, Defaults.UNIT),
                ),
                playlist = Settings.Playlist(
                    items = playlistItems(pl, p, d.background.playlist.items),
                    intervalSec = pl.int("intervalSec", d.background.playlist.intervalSec, Defaults.PLAYLIST_INTERVAL_SEC),
                    shuffle = pl.bool("shuffle", d.background.playlist.shuffle),
                    fadeMs = pl.int("fadeMs", d.background.playlist.fadeMs, Defaults.FADE_MS),
                ),
                manualFadeMs = bg.int("manualFadeMs", d.background.manualFadeMs, Defaults.FADE_MS),
            ),
            render = render,
            text = Settings.Text(
                enabled = tx.bool("enabled", d.text.enabled),
                source = tx.choice("source", d.text.source, Defaults.TEXT_SOURCES),
                fixed = tx.text("fixed", d.text.fixed, Defaults.MAX_FIXED_TEXT),
                listFiles = tx.fileList("listFiles", d.text.listFiles),
                intervalSec = tx.int("intervalSec", d.text.intervalSec, Defaults.TEXT_INTERVAL_SEC),
                shuffle = tx.bool("shuffle", d.text.shuffle),
                font = tx.string("font", d.text.font, Defaults::isFont),
                sizePct = tx.float("sizePct", d.text.sizePct, Defaults.TEXT_SIZE_PCT),
                color = tx.string("color", d.text.color, Defaults::isColor).uppercase(),
                opacity = tx.float("opacity", d.text.opacity, Defaults.UNIT),
                anchor = tx.choice("anchor", d.text.anchor, Defaults.ANCHORS),
                offsetPct = tx.pct2("offsetPct", d.text.offsetPct, Defaults.OFFSET_PCT),
                outline = tx.bool("outline", d.text.outline),
            ),
            image = Settings.Image(
                enabled = im.bool("enabled", d.image.enabled),
                file = im.string("file", d.image.file, Defaults::isFileName),
                scalePct = im.float("scalePct", d.image.scalePct, Defaults.IMAGE_SCALE_PCT),
                opacity = im.float("opacity", d.image.opacity, Defaults.UNIT),
                anchor = im.choice("anchor", d.image.anchor, Defaults.ANCHORS),
                offsetPct = im.pct2("offsetPct", d.image.offsetPct, Defaults.OFFSET_PCT),
            ),
            debug = Settings.Debug(showStats = r.obj("debug").bool("showStats", d.debug.showStats)),
        )
        return Decoded(s, p)
    }

    private fun playlistItems(pl: Fields, p: MutableList<String>, default: List<PlaylistItem>): List<PlaylistItem> {
        val raw = pl.list("items") ?: return default
        val items = mutableListOf<PlaylistItem>()
        raw.forEachIndexed { i, v ->
            val o = v as? Map<*, *>
            val file = o?.get("file") as? String
            val scene = o?.get("scene") as? String
            when {
                items.size >= Defaults.MAX_PLAYLIST_ITEMS -> { p += "background.playlist.items: more than ${Defaults.MAX_PLAYLIST_ITEMS}, rest dropped"; return items }
                file != null && Defaults.isFileName(file) -> items += PlaylistItem.File(file)
                scene != null && Defaults.isId(scene) -> items += PlaylistItem.Scene(scene)
                else -> p += "background.playlist.items[$i]: not a {file} or {scene}, dropped"
            }
        }
        return items
    }

    fun encode(s: Settings): String = write(tree(s))

    /** Merge only supplied leaves. Invalid values fall back to the current value, independently. */
    fun patch(current: Settings, patch: Map<*, *>): Decoded {
        fun merge(base: Map<*, *>, change: Map<*, *>): Map<Any?, Any?> = base.toMutableMap().apply {
            for ((key, value) in change) {
                if (!base.containsKey(key)) continue
                val previous = base[key]
                this[key] = if (previous is Map<*, *> && value is Map<*, *>) merge(previous, value) else value
            }
        }
        return decode(merge(tree(current), patch), current)
    }

    fun tree(s: Settings): Map<String, Any?> = linkedMapOf(
        "schema" to s.schema,
        "menuCode" to s.menuCode,
        "output" to linkedMapOf("profile" to s.output.profile, "safeMarginPct" to pct(s.output.safeMarginPct)),
        "background" to linkedMapOf(
            "mode" to s.background.mode,
            "shader" to linkedMapOf("file" to s.background.shader.file),
            "video" to linkedMapOf("file" to s.background.video.file, "volume" to s.background.video.volume),
            "playlist" to linkedMapOf(
                "items" to s.background.playlist.items.map {
                    when (it) {
                        is PlaylistItem.File -> linkedMapOf("file" to it.file)
                        is PlaylistItem.Scene -> linkedMapOf("scene" to it.id)
                    }
                },
                "intervalSec" to s.background.playlist.intervalSec,
                "shuffle" to s.background.playlist.shuffle,
                "fadeMs" to s.background.playlist.fadeMs,
            ),
            "manualFadeMs" to s.background.manualFadeMs,
        ),
        "render" to linkedMapOf(
            "adaptive" to s.render.adaptive, "maxStep" to s.render.maxStep,
            "minStep" to s.render.minStep, "filter" to s.render.filter,
        ),
        "text" to with(s.text) {
            linkedMapOf(
                "enabled" to enabled, "source" to source, "fixed" to fixed, "listFiles" to listFiles,
                "intervalSec" to intervalSec, "shuffle" to shuffle,
                "font" to font, "sizePct" to sizePct, "color" to color, "opacity" to opacity,
                "anchor" to anchor, "offsetPct" to pct(offsetPct), "outline" to outline,
            )
        },
        "image" to with(s.image) {
            linkedMapOf(
                "enabled" to enabled, "file" to file, "scalePct" to scalePct, "opacity" to opacity,
                "anchor" to anchor, "offsetPct" to pct(offsetPct),
            )
        },
        "debug" to linkedMapOf("showStats" to s.debug.showStats),
    )

    private fun pct(v: Settings.Pct2) = linkedMapOf("x" to v.x, "y" to v.y)

    /** Same rules as reading a file: what update() applies to any change. */
    fun normalize(s: Settings): Decoded = decode(tree(s))

    // ------------------------------------------------------------------ field readers

    private class Fields(val path: String, val map: Map<*, *>?, val p: MutableList<String>) {
        private fun name(key: String) = if (path.isEmpty()) key else "$path.$key"

        /** Raw value, or null when absent (silent) or of the wrong type (reported). */
        private inline fun <reified T> get(key: String, expected: String): T? {
            val v = map?.get(key) ?: return null
            if (v is T) return v
            p += "${name(key)}: expected $expected, got ${describe(v)}; default used"
            return null
        }

        fun obj(key: String): Fields = Fields(name(key), get<Map<*, *>>(key, "an object"), p)
        fun list(key: String): List<*>? = get<List<*>>(key, "a list")
        fun bool(key: String, def: Boolean): Boolean = get<Boolean>(key, "true or false") ?: def

        fun int(key: String, def: Int, range: IntRange): Int {
            val d = get<Number>(key, "a number")?.toDouble() ?: return def
            val v = Math.round(d.coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble())).toInt()
            return clamp(key, v, range.first, range.last)
        }

        fun float(key: String, def: Float, range: ClosedFloatingPointRange<Float>): Float {
            val d = get<Number>(key, "a number")?.toDouble() ?: return def
            return clamp(key, d.toFloat(), range.start, range.endInclusive)
        }

        private fun <N : Comparable<N>> clamp(key: String, v: N, lo: N, hi: N): N {
            val c = v.coerceIn(lo, hi)
            if (c != v) p += "${name(key)}: $v out of [$lo, $hi], clamped to $c"
            return c
        }

        fun choice(key: String, def: String, allowed: List<String>): String =
            string(key, def) { it in allowed }

        fun string(key: String, def: String, valid: (String) -> Boolean): String {
            val v = get<String>(key, "a string") ?: return def
            if (valid(v)) return v
            p += "${name(key)}: invalid value \"${v.take(40)}\"; default used"
            return def
        }

        fun text(key: String, def: String, maxLen: Int): String {
            val v = get<String>(key, "a string") ?: return def
            if (v.length <= maxLen) return v
            p += "${name(key)}: longer than $maxLen characters, cut"
            return v.take(maxLen)
        }

        fun fileList(key: String, def: List<String>): List<String> {
            val raw = list(key) ?: return def
            val out = mutableListOf<String>()
            raw.forEachIndexed { i, v ->
                if (v is String && Defaults.isFileName(v) && out.size < Defaults.MAX_LIST_FILES) out += v
                else p += "${name(key)}[$i]: not a file name (or list too long), dropped"
            }
            return out
        }

        fun pct2(key: String, def: Settings.Pct2, range: ClosedFloatingPointRange<Float>): Settings.Pct2 {
            val o = obj(key)
            return Settings.Pct2(o.float("x", def.x, range), o.float("y", def.y, range))
        }

        private fun describe(v: Any?) = when (v) {
            is String -> "a string"; is Number -> "a number"; is Boolean -> "a boolean"
            is Map<*, *> -> "an object"; is List<*> -> "a list"; else -> "null"
        }
    }

    // ------------------------------------------------------------------ minimal JSON

    /** Parses JSON. Objects -> LinkedHashMap, arrays -> List, numbers -> Double, null -> null. */
    fun parse(text: String): Any? {
        val r = Parser(text)
        r.ws()
        val v = r.value(0)
        r.ws()
        if (r.i != text.length) r.fail("trailing characters")
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun fail(msg: String): Nothing = throw JsonException("$msg at offset $i")

        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }

        fun value(depth: Int): Any? {
            if (depth > 32) fail("nesting too deep")
            if (i >= s.length) fail("unexpected end")
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("unexpected '$c'")
            }
        }

        private fun word(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) fail("bad literal")
            i += w.length
            return v
        }

        private fun obj(depth: Int): Map<String, Any?> {
            val m = LinkedHashMap<String, Any?>()
            i++; ws()
            if (i < s.length && s[i] == '}') { i++; return m }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') fail("expected a key")
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++; ws()
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) { ',' -> continue; '}' -> return m; else -> { i--; fail("expected ',' or '}'") } }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            val l = ArrayList<Any?>()
            i++; ws()
            if (i < s.length && s[i] == ']') { i++; return l }
            while (true) {
                ws()
                l += value(depth + 1)
                ws()
                if (i >= s.length) fail("unexpected end")
                when (s[i++]) { ',' -> continue; ']' -> return l; else -> { i--; fail("expected ',' or ']'") } }
            }
        }

        private fun str(): String {
            val b = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) fail("unterminated string")
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated string")
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                            'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) fail("bad \\u escape")
                                b.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail("bad \\u escape"))
                                i += 4
                            }
                            else -> fail("bad escape")
                        }
                    }
                    c < ' ' -> fail("control character in string")
                    else -> b.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = i
            if (s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            return s.substring(start, i).toDoubleOrNull()?.takeIf { it.isFinite() } ?: run { i = start; fail("bad number") }
        }
    }

    /** Pretty JSON, 2-space indent, keys in insertion order. */
    fun write(v: Any?): String = StringBuilder().also { write(it, v, 0) }.append('\n').toString()

    private fun write(b: StringBuilder, v: Any?, ind: Int) {
        when (v) {
            null -> b.append("null")
            is String -> quote(b, v)
            is Boolean, is Int, is Long -> b.append(v.toString())
            is Float -> b.append(if (v.isFinite()) v.toString() else "0")
            is Double -> b.append(if (v.isFinite()) v.toString() else "0")
            is Map<*, *> -> {
                if (v.isEmpty()) { b.append("{}"); return }
                b.append("{\n")
                v.entries.forEachIndexed { n, (k, x) ->
                    b.append(" ".repeat(ind + 2)); quote(b, k.toString()); b.append(": "); write(b, x, ind + 2)
                    b.append(if (n < v.size - 1) ",\n" else "\n")
                }
                b.append(" ".repeat(ind)).append('}')
            }
            is List<*> -> {
                if (v.isEmpty()) { b.append("[]"); return }
                b.append("[\n")
                v.forEachIndexed { n, x ->
                    b.append(" ".repeat(ind + 2)); write(b, x, ind + 2)
                    b.append(if (n < v.size - 1) ",\n" else "\n")
                }
                b.append(" ".repeat(ind)).append(']')
            }
            else -> quote(b, v.toString())
        }
    }

    private fun quote(b: StringBuilder, s: String) {
        b.append('"')
        for (c in s) when {
            c == '"' -> b.append("\\\"")
            c == '\\' -> b.append("\\\\")
            c == '\n' -> b.append("\\n")
            c == '\r' -> b.append("\\r")
            c == '\t' -> b.append("\\t")
            c < ' ' -> b.append(String.format("\\u%04x", c.code))
            else -> b.append(c)
        }
        b.append('"')
    }
}
