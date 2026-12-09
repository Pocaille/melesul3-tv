package com.pocaille.mediaplayer.menu

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.pocaille.mediaplayer.background.BackgroundController
import com.pocaille.mediaplayer.background.ShaderLibrary
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import com.pocaille.mediaplayer.settings.SettingsStore
import com.pocaille.mediaplayer.server.Wifi
import java.io.File
import java.util.concurrent.Executor
import java.util.Locale
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.roundToInt

/** Layer 3: event-driven native Canvas, no animation or transition. onDraw only replays cached
 * primitives and strings; no allocation, I/O, GL wait, text layout or logging in that method.
 * Look (T7b): 8-bit VCR OSD, solid blue, Press Start 2P on its 8-dot grid, no anti-aliasing. */
class RemoteMenu(ctx: Context, private val store: SettingsStore, private val storage: Storage,
                 private val library: ShaderLibrary, private val io: Executor,
                 wifiService: Wifi,
                 private val background: BackgroundController, private val identify: (String) -> Unit) : View(ctx) {
    private val model = RemoteMenuModel()
    private var catalog = MenuCatalog()
    private var network = WifiSnapshot()
    private val wifi = WifiScreen(ctx, wifiService, ::networkChanged)
    private var target: WifiNetwork? = null
    private var keyboard: OnScreenKeyboard? = null
    private var enteringSsid = false
    private var title = "SETTINGS"
    private var message = ""
    private var alive = false
    private var catalogGeneration = 0
    // No ANTI_ALIAS_FLAG: font sizes are multiples of 8 px and positions whole pixels, so glyph dots stay square.
    private val paint = Paint().apply { typeface = pixelFont(ctx); isSubpixelText = false }
    private val fill = Paint()
    private data class Text(val value: String, val x: Float, val y: Float, val size: Float, val color: Int)
    private data class Cell(val left: Float, val top: Float, val right: Float, val bottom: Float, val color: Int)
    private var texts: List<Text> = emptyList()
    private var cells: List<Cell> = emptyList()
    private var panelWidth = 0f
    private var pendingKeyAt = -1L
    private var pendingKeys = 0
    private var worstLatencyMs = -1L
    private var drawnKeys = 0
    private var drawnAt = 0L
    private var draws = 0L
    private var awaitingFirstDraw = false
    private val reserveBudget = object : Runnable {
        override fun run() {
            if (!alive || !model.isOpen) return
            if (awaitingFirstDraw) postDelayed(this, 8) else background.setMenuOpen(true)
        }
    }
    private val reportDraw = object : Runnable {
        override fun run() {
            if (!alive) return
            if (drawnKeys > 0) {
                Log.i(TAG, "menu drawn: uptimeMs=$drawnAt latencyMs=$worstLatencyMs keys=$drawnKeys screen=${model.screen} selected=${model.selected} draws=$draws hardware=true viewport=${width}x$height")
                drawnKeys = 0; worstLatencyMs = -1
            }
            if (pendingKeys > 0 && model.isOpen) postDelayed(this, 40)
        }
    }
    private val idle = Runnable { if (model.expire(SystemClock.uptimeMillis())) hide("idle") }
    private val headerTick = object : Runnable {
        override fun run() {
            if (!alive || !model.isOpen) return
            rebuild()
            postDelayed(this, 1_000)
        }
    }
    private val settingsListener: (Settings, Settings) -> Unit = { _, _ -> post {
        if (alive && model.isOpen && model.screen == RemoteMenuModel.Screen.MAIN) { model.replace(mainRows()); rebuild() }
    } }

    init { visibility = GONE; isFocusable = false; isClickable = false }
    val isOpen get() = model.isOpen

    fun start() { alive = true; store.addListener(settingsListener); wifi.start(); refreshCatalog() }
    fun stop() {
        close("stop"); alive = false; catalogGeneration++
        store.removeListener(settingsListener); wifi.stop()
        removeCallbacks(reportDraw); removeCallbacks(headerTick); removeCallbacks(idle); removeCallbacks(reserveBudget)
    }

    fun open(eventTimeMs: Long) {
        if (!alive || model.isOpen) return
        message = ""; title = "SETTINGS"
        model.open(mainRows(), SystemClock.uptimeMillis())
        visibility = VISIBLE
        awaitingFirstDraw = true
        markKey(eventTimeMs); armIdle(); rebuild()
        // First menu draw is submitted before the background surface is resized.
        post(reserveBudget)
        wifi.watch(true); refreshCatalog(); headerTick.run()
        Log.i(TAG, "menu opened: uptimeMs=${SystemClock.uptimeMillis()}")
    }

    fun close(reason: String = "back") { if (model.isOpen) { model.close(); hide(reason) } }
    private fun hide(reason: String) {
        visibility = GONE
        keyboard?.clear(); keyboard = null; target = null; enteringSsid = false
        texts = emptyList(); cells = emptyList(); pendingKeyAt = -1; pendingKeys = 0
        wifi.watch(false); background.setMenuOpen(false)
        removeCallbacks(idle); removeCallbacks(headerTick); removeCallbacks(reserveBudget)
        Log.i(TAG, "menu closed: reason=$reason uptimeMs=${SystemClock.uptimeMillis()}")
    }

    /** Every down uses this path, including held arrows and adb input. Ups only extend inactivity. */
    fun touch() { model.touch(SystemClock.uptimeMillis()); armIdle() }
    fun key(key: MenuKey, digit: Int?, eventTimeMs: Long, repeat: Boolean) {
        if (!model.isOpen) return
        touch()
        if (repeat && key !in ARROWS) return
        markKey(eventTimeMs)
        val k = keyboard
        if (k != null && key != MenuKey.BACK) {
            val result = if (digit != null) k.digit(digit) else k.key(key)
            when (result) {
                OnScreenKeyboard.Result.SUBMIT, OnScreenKeyboard.Result.SAVE_ONLY -> submitKeyboard(result == OnScreenKeyboard.Result.SUBMIT)
                else -> Unit
            }
        } else {
            when (val effect = model.key(key, SystemClock.uptimeMillis())) {
                RemoteMenuModel.Effect.Closed -> { hide("back"); return }
                RemoteMenuModel.Effect.Back -> {
                    keyboard?.clear(); keyboard = null; enteringSsid = false; message = ""
                    refreshPage()
                }
                is RemoteMenuModel.Effect.Change -> store.update("remote") { MenuSettings.change(it, catalog, effect.id, effect.direction) }
                is RemoteMenuModel.Effect.Activate -> activate(effect.id)
                RemoteMenuModel.Effect.None -> Unit
            }
        }
        if (model.isOpen) { refreshPage(); rebuild() }
    }

    private fun activate(id: String) {
        when (model.screen) {
            RemoteMenuModel.Screen.MAIN -> when (id) {
                "wifi" -> { model.push(RemoteMenuModel.Screen.WIFI, wifiRows()); title = "WI-FI"; wifi.refresh() }
                "shuffle" -> store.update("remote") { MenuSettings.change(it, catalog, id, 1) } // OK ticks the checkbox too.
                "identify" -> { identify(address()); close("identify") }
                "close" -> close("action")
            }
            RemoteMenuModel.Screen.WIFI -> when (id) {
                "refresh" -> wifi.refresh()
                "add" -> { target = null; enteringSsid = true; showKeyboard(OnScreenKeyboard(maxLength = 32), "NETWORK NAME") }
                "wifi-back" -> model.key(MenuKey.BACK, SystemClock.uptimeMillis())
                else -> {
                    target = if (id.startsWith("saved:") || id.startsWith("forget:")) network.saved.firstOrNull { it.id.toString() == id.substringAfter(':') }
                        else network.visible.firstOrNull { visibleId(it) == id }
                    target?.let {
                        model.push(RemoteMenuModel.Screen.NETWORK, networkRows(it)); title = it.ssid; message = ""
                        when {
                            id.startsWith("forget:") -> activate("forget")
                            it.id != null -> wifi.connect(it)
                            it.security == "WPA2" -> passwordKeyboard(it)
                        }
                    }
                }
            }
            RemoteMenuModel.Screen.NETWORK -> target?.let { n -> when (id) {
                "connect" -> if (n.id != null) wifi.connect(n) else if (n.security == "open") wifi.add(n.ssid, "", "open", true) else passwordKeyboard(n)
                "password" -> passwordKeyboard(n)
                "forget" -> { model.push(RemoteMenuModel.Screen.FORGET, listOf(MenuRow("cancel", "CANCEL"), MenuRow("confirm", "FORGET NETWORK"))); title = "FORGET ${n.ssid}?" }
            } }
            RemoteMenuModel.Screen.FORGET -> {
                if (id == "confirm") target?.let(wifi::forget)
                model.key(MenuKey.BACK, SystemClock.uptimeMillis())
            }
            RemoteMenuModel.Screen.KEYBOARD -> Unit
        }
    }

    private fun passwordKeyboard(n: WifiNetwork) { enteringSsid = false; showKeyboard(OnScreenKeyboard(allowSaveOnly = true), "PASSWORD · ${n.ssid}") }
    private fun showKeyboard(k: OnScreenKeyboard, heading: String) {
        keyboard = k; message = ""; title = heading
        model.push(RemoteMenuModel.Screen.KEYBOARD, emptyList())
    }
    private fun submitKeyboard(connect: Boolean) {
        val k = keyboard ?: return
        if (enteringSsid) {
            val ssid = k.text
            if (ssid.toByteArray().size !in 1..32) { message = "Use 1–32 bytes for the network name"; return }
            k.clear(); keyboard = null
            model.key(MenuKey.BACK, SystemClock.uptimeMillis())
            val saved = network.saved.firstOrNull { it.ssid == ssid }
            target = saved ?: WifiNetwork(ssid, "WPA2")
            model.push(RemoteMenuModel.Screen.NETWORK, networkRows(target!!)); title = ssid
            if (saved == null) passwordKeyboard(target!!)
            return
        }
        val n = target ?: return
        val password = k.text
        if (!(password.length in 8..63 && password.all { it.code in 32..126 }) && !password.matches(HEX_KEY)) {
            message = "Use 8–63 characters or 64 hex digits"; return
        }
        wifi.add(n.ssid, password, n.security, connect)
        k.clear(); keyboard = null
        model.key(MenuKey.BACK, SystemClock.uptimeMillis())
        message = if (connect) "Connecting…" else "Saving…"
    }

    private fun mainRows() = MenuSettings.rows(store.current, catalog)
    private fun visibleId(n: WifiNetwork) = "visible:${n.ssid}:${n.security}"
    private fun wifiRows(): List<MenuRow> {
        val rows = mutableListOf(MenuRow("refresh", "REFRESH", network.scanStatus), MenuRow("add", "ADD NETWORK…"))
        network.saved.forEach { n ->
            rows += MenuRow("saved:${n.id}", n.ssid, if (n.id == network.currentId) "Current · ${n.security}" else "Saved · OK connects")
            if (n.id != network.currentId) rows += MenuRow("forget:${n.id}", "FORGET ${n.ssid}…")
        }
        network.visible.filter { v -> network.saved.none { it.ssid == v.ssid && it.security == v.security } }.forEach { n ->
            rows += MenuRow(visibleId(n), n.ssid, "${n.levelDbm} dBm · ${n.security}")
        }
        rows += MenuRow("wifi-back", "BACK")
        return rows
    }
    private fun networkRows(n: WifiNetwork): List<MenuRow> = buildList {
        if (n.supported) add(MenuRow("connect", if (n.id == network.currentId && n.id != null) "CONNECTED" else "CONNECT"))
        else add(MenuRow("unsupported", "UNSUPPORTED", "WPA2 or open only"))
        if (n.id != null && n.id != network.currentId) add(MenuRow("forget", "FORGET…"))
    }
    private fun networkChanged(value: WifiSnapshot) {
        network = value
        if (!alive || !model.isOpen) return
        if (keyboard == null) message = ""
        val selectedNetwork = target
        if (model.screen == RemoteMenuModel.Screen.NETWORK && selectedNetwork?.id != null && network.saved.none { it.id == selectedNetwork.id }) {
            model.key(MenuKey.BACK, model.lastKeyMs) // Async refresh must not extend the key-only idle deadline.
            target = null
        }
        target?.let { old -> network.saved.firstOrNull { it.ssid == old.ssid && it.security == old.security }?.let { target = it } }
        refreshPage(); rebuild()
    }
    private fun refreshPage() {
        when (model.screen) {
            RemoteMenuModel.Screen.MAIN -> { title = "SETTINGS"; model.replace(mainRows()) }
            RemoteMenuModel.Screen.WIFI -> { title = "WI-FI"; model.replace(wifiRows()) }
            RemoteMenuModel.Screen.NETWORK -> target?.let { title = it.ssid; model.replace(networkRows(it)) }
            else -> Unit
        }
    }
    private fun refreshCatalog() {
        val g = ++catalogGeneration
        io.execute {
            fun files(dir: File, extensions: Set<String>) = dir.listFiles().orEmpty().filter {
                Defaults.isFileName(it.name) && it.isFile && it.extension.lowercase() in extensions
            }.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER)
            val c = MenuCatalog(library.scan().map { it.name to it.meta.title },
                files(storage.videosDir, setOf("mp4", "mkv", "mov", "webm")), files(storage.textsDir, setOf("txt")), files(storage.imagesDir, setOf("png")))
            post { if (alive && g == catalogGeneration) { catalog = c; if (model.isOpen) { refreshPage(); rebuild() } } }
        }
    }
    private fun address() = network.ip?.let { "http://$it:8080" } ?: "http://<no IP>:8080"
    private fun armIdle() { removeCallbacks(idle); postDelayed(idle, RemoteMenuModel.IDLE_MS) }
    private fun markKey(at: Long) {
        if (pendingKeyAt < 0) pendingKeyAt = at
        pendingKeys++
        removeCallbacks(reportDraw); postDelayed(reportDraw, 40)
    }

    /** Diagnostics deliberately exclude entered text/passwords. */
    fun state(): Map<String, Any?> = mapOf("open" to model.isOpen, "screen" to model.screen.name, "lastKeyMs" to model.lastKeyMs,
        "selected" to model.selected, "row" to model.rows.getOrNull(model.selected)?.id, "title" to if (keyboard == null) title else "Keyboard",
        "rows" to if (keyboard == null) model.rows.map { mapOf("id" to it.id, "label" to it.label, "value" to it.value) } else emptyList<Any>(),
        "currentNetworkId" to network.currentId, "currentSsid" to network.currentSsid, "status" to network.status,
        "scanRevision" to network.scanRevision, "scanStatus" to network.scanStatus,
        "keyboardRow" to keyboard?.row, "keyboardColumn" to keyboard?.column, "textLength" to keyboard?.text?.length,
        "background" to background.apiState())

    fun status() {
        fun json(value: Any?) = com.pocaille.mediaplayer.settings.SettingsJson.write(value).replace("\n", "")
        val snapshot = state()
        Log.i(TAG, "menu status: " + json(snapshot - "rows"))
        // One bounded log line per row avoids logcat's ~4 KiB message truncation on a busy Wi-Fi scan.
        (snapshot["rows"] as List<*>).forEach { Log.i(TAG, "menu row: " + json(it)) }
        Log.i(TAG, "menu status end")
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { if (model.isOpen) rebuild() }

    /** Layout on a grid of s = height / 270 px (4 px in 1080p): every font is 6s, 8s or 10s (6, 8 or 10 px
     * per font dot at s = 1) and every edge falls on a whole pixel. Text is cut by character count: the
     * pixel font is monospace (advance = 1 em), so no measureText/breakText is needed. */
    private fun rebuild() {
        if (width <= 0 || height <= 0 || !model.isOpen) return
        val s = (height / 270).coerceAtLeast(1).toFloat()
        // Blue area ends before x = 1000 in 1080p: check-t7 requires the background to stay visible on the right.
        panelWidth = min(246 * s, (width * .52f).toInt().toFloat())
        val pl = 6 * s; val pr = panelWidth - 6 * s
        val x0 = 10 * s; val x1 = pr - 4 * s; val vx = x0 + 110 * s
        val ts = mutableListOf<Text>(); val cs = mutableListOf<Cell>()
        fun rect(l: Float, t: Float, r: Float, b: Float, color: Int) { cs += Cell(l, t, r, b, color) }
        fun frame(l: Float, t: Float, r: Float, b: Float, color: Int) {
            rect(l, t, r, t + s, color); rect(l, b - s, r, b, color); rect(l, t + s, l + s, b - s, color); rect(r - s, t + s, r, b - s, color)
        }
        /** Returns true when [value] had to be cut. */
        fun text(value: String, x: Float, baseline: Float, size: Float, color: Int, maxWidth: Float = x1 - x, upper: Boolean = true): Boolean {
            val v = if (upper) value.uppercase(Locale.ROOT) else value
            val max = (maxWidth / size).toInt().coerceAtLeast(1)
            val cut = v.length > max
            // Press Start 2P draws its caps one dot above the baseline: shift so [baseline] is the bottom of the caps.
            ts += Text(if (cut) v.take(max - 1) + "…" else v, x, baseline + size / 8, size, color)
            return cut
        }
        fun right(value: String, xr: Float, baseline: Float, size: Float, color: Int, upper: Boolean = true) =
            text(value, xr - value.length * size, baseline, size, color, value.length * size, upper)
        fun center(value: String, baseline: Float, size: Float, color: Int) =
            text(value, ((x0 + x1 - value.length * size) / 2 / s).roundToInt() * s, baseline, size, color)
        /** Right-pointing triangle: columns of 7, 5, 3, 1 dots (or 5, 3, 1). */
        fun arrow(x: Float, top: Float, dots: Int, color: Int, left: Boolean = false) {
            val n = (dots + 1) / 2
            for (k in 0 until n) { val cx = if (left) x + (n - 1 - k) * s else x + k * s; rect(cx, top + k * s, cx + s, top + (dots - k) * s, color) }
        }
        /** Square box, inside = row background (white on the selected bar), yellow core when on. */
        fun checkbox(x: Float, top: Float, selected: Boolean, on: Boolean) {
            rect(x + s, top + s, x + 7 * s, top + 7 * s, if (selected) WHITE else BLUE); frame(x, top, x + 8 * s, top + 8 * s, if (selected) BLUE else WHITE)
            if (on) rect(x + 2 * s, top + 2 * s, x + 6 * s, top + 6 * s, YELLOW)
        }
        /** Segmented bar: [filled] light segments, then dim ones; the last filled segment is the yellow cursor. */
        fun bar(x: Float, top: Float, count: Int, step: Float, filled: Int, selected: Boolean) {
            for (k in 0 until count) {
                val l = x + k * step
                if (k == filled - 1) rect(l, top + 3 * s, l + step - s, top + 12 * s, YELLOW)
                else rect(l, top + 4 * s, l + step - s, top + 11 * s, if (k < filled) (if (selected) BLUE else WHITE) else if (selected) SEG_OFF_SELECTED else SEG_OFF)
            }
            if (filled <= 0) rect(x - 2 * s, top + 3 * s, x - s, top + 12 * s, YELLOW)
        }
        fun dotted(y: Float) { var x = x0; while (x < x1) { rect(x, y, x + s, y + s, WHITE); x += 2 * s } }

        // Full-height solid blue, then the header.
        rect(0f, 0f, panelWidth, height.toFloat(), BLUE)
        text("MELESUL3.TV", x0, 16 * s, 10 * s, PALE_YELLOW)
        val ssid = network.currentSsid ?: "NO WI-FI"
        val ssidChars = ((x1 - x0) / (6 * s)).toInt() - address().length - 2
        text(address(), x0, 26 * s, 6 * s, WHITE, upper = false)
        if (ssidChars > 0) right(if (ssid.length <= ssidChars) ssid else ssid.take(ssidChars - 1) + "…", x1, 26 * s, 6 * s, WHITE, upper = false)
        text(background.statsLine().ifEmpty { "Waiting for background" }, x0, 34 * s, 6 * s, DIM)

        // Panel: white frame, white title bar with blue text.
        val pt = 40 * s; val pb = 244 * s
        frame(pl, pt, pr, pb, WHITE)
        rect(pl + s, pt + s, pr - s, pt + 13 * s, TITLE_BAR)
        val k = keyboard
        val counter = if (k != null) "${k.text.length}/${k.maxLength}" else "${model.selected + 1}/${model.rows.size}"
        text(title, x0, pt + 11 * s, 8 * s, BLUE, x1 - x0 - (counter.length + 1) * 6 * s, upper = false)
        right(counter, x1, pt + 11 * s, 6 * s, BLUE)
        var detail: String
        var detailUpper = true
        val help: String
        if (k == null) {
            val capacity = 10
            val first = (model.selected - capacity + 1).coerceAtLeast(0)
            val last = min(first + capacity, model.rows.size)
            val settings = store.current
            detail = ""
            for (i in first until last) {
                val row = model.rows[i]
                val top = 55 * s + (i - first) * 15 * s
                val selected = i == model.selected
                val fg = if (selected) BLUE else WHITE
                val base = top + 11 * s
                if (selected) { rect(x0 - 2 * s, top + s, x1 + 2 * s, top + 14 * s, WHITE); arrow(x0, top + 4 * s, 7, BLUE) }
                var lx = x0 + 6 * s
                val keepCase = row.id.startsWith("saved:") || row.id.startsWith("visible:") || row.id.startsWith("forget:")
                val current = row.id.startsWith("saved:") && row.id == "saved:${network.currentId}"
                when {
                    row.id == "shuffle" -> { checkbox(lx, top + 3 * s, selected, settings.background.playlist.shuffle); lx += 11 * s }
                    row.id.startsWith("saved:") -> { checkbox(lx, top + 3 * s, selected, current); lx += 11 * s }
                }
                val labelEnd = when {
                    row.id == "shuffle" || row.value.isEmpty() -> x1
                    row.adjustable -> vx - 5 * s
                    else -> vx - 2 * s
                }
                val labelCut = text(row.label, lx, base, 8 * s, fg, labelEnd - lx, upper = !keepCase)
                var cut = false
                when {
                    row.id == "shuffle" -> Unit
                    row.id == "volume" || row.id == "interval" || row.id == "text-size" -> {
                        val count = if (row.id == "volume") 10 else 16
                        val step = if (row.id == "volume") 6 * s else 4 * s
                        val fraction = when (row.id) {
                            "volume" -> settings.background.video.volume
                            "interval" -> (ln(settings.background.playlist.intervalSec / 5.0) / ln(86_400 / 5.0)).toFloat()
                            else -> (settings.text.sizePct - 1f) / 49f
                        }.coerceIn(0f, 1f)
                        bar(vx, top, count, step, (fraction * count).roundToInt(), selected)
                        val size = if (row.value.length * 8 * s <= x1 - vx - count * step - 3 * s) 8 * s else 6 * s
                        right(row.value, x1, base, size, fg)
                    }
                    row.adjustable -> {
                        frame(vx, top + 2 * s, x1, top + 13 * s, fg)
                        cut = text(row.value, vx + 3 * s, base, 8 * s, fg, x1 - vx - 10 * s)
                        arrow(x1 - 5 * s, top + 5 * s, 5, fg)
                        if (selected) arrow(vx - 4 * s, top + 5 * s, 5, fg, left = true)
                    }
                    row.id.startsWith("visible:") -> {
                        val dbm = network.visible.firstOrNull { visibleId(it) == row.id }?.levelDbm ?: -100
                        val level = when { dbm >= -55 -> 4; dbm >= -65 -> 3; dbm >= -75 -> 2; else -> 1 }
                        bar(vx + 2 * s, top, 4, 3 * s, level, selected)
                        cut = text(row.value, vx + 16 * s, base, 6 * s, if (selected) BLUE else DIM)
                    }
                    row.value.isNotEmpty() -> cut = text(row.value, vx, base, 6 * s, if (selected) BLUE else if (current) PALE_YELLOW else DIM)
                }
                if (selected) detailUpper = !(labelCut && keepCase)
                if (selected) detail = when {
                    labelCut -> row.label
                    cut -> row.value
                    row.adjustable && row.id == "shuffle" -> "OK OR ← → TICKS THE BOX"
                    row.adjustable -> "← → CHANGES THE VALUE"
                    row.id.startsWith("saved:") && !current -> "OK CONNECTS"
                    else -> "OK SELECTS"
                }
            }
            help = if (model.screen == RemoteMenuModel.Screen.MAIN) "PRESS BACK TO EXIT" else "PRESS BACK TO RETURN"
        } else {
            // Text field, always in clear: 3 lines of 8s characters, static yellow cursor block.
            val perLine = ((x1 - x0 - 6 * s) / (8 * s)).toInt()
            frame(x0, 57 * s, x1, 92 * s, WHITE)
            val value = k.text
            for (line in 0..2) {
                val part = value.drop(line * perLine).take(perLine)
                if (part.isNotEmpty()) text(part, x0 + 3 * s, (68 + line * 10) * s, 8 * s, WHITE, upper = false)
            }
            val at = value.length.coerceAtMost(perLine * 3 - 1)
            val cx = x0 + 3 * s + (at % perLine) * 8 * s
            val cy = (61 + (at / perLine) * 10) * s
            rect(cx, cy, cx + 7 * s, cy + 7 * s, PALE_YELLOW)
            val labels = k.labels()
            val gap = 2 * s
            labels.forEachIndexed { r, row ->
                val top = (96 + r * 13) * s
                val actions = r == labels.lastIndex
                val size = if (actions) 6 * s else 8 * s
                val weights = row.map { if (actions) it.length + 2 else 1 }
                val unit = (x1 - x0 + gap) / weights.sum()
                var l = x0
                row.forEachIndexed { c, label ->
                    val r0 = if (c == row.lastIndex) x1 else (l + weights[c] * unit - gap).toInt().toFloat()
                    val selected = r == k.row && c == k.column
                    val active = actions && c == 0 && k.uppercase
                    if (selected || active) rect(l, top, r0, top + 12 * s, if (selected) WHITE else PALE_YELLOW) else frame(l, top, r0, top + 12 * s, WHITE)
                    val shown = if (actions && label != "abc") label.uppercase(Locale.ROOT) else label
                    val tx = ((l + r0 - shown.length * size) / 2).toInt().toFloat()
                    text(shown, tx, top + (if (actions) 9 else 10) * s, size, if (selected || active) BLUE else WHITE, r0 - tx, upper = false)
                    l = r0 + gap
                }
            }
            detail = if (k.allowSaveOnly) "SHOWN IN CLEAR · DIGITS TYPE DIRECTLY" else "DIGIT KEYS TYPE DIRECTLY"
            help = "PRESS BACK TO CANCEL"
        }
        text(detail, x0, 213 * s, 6 * s, WHITE, upper = detailUpper)
        text(message.ifEmpty { network.status }, x0, 222 * s, 6 * s, PALE_YELLOW)
        dotted(226 * s)
        center(help, 239 * s, 8 * s, DIM)
        texts = ts; cells = cs; invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var i = 0
        while (i < cells.size) { val c = cells[i++]; fill.color = c.color; canvas.drawRect(c.left, c.top, c.right, c.bottom, fill) }
        i = 0
        while (i < texts.size) { val t = texts[i++]; paint.color = t.color; paint.textSize = t.size; canvas.drawText(t.value, t.x, t.y, paint) }
        draws++
        if (canvas.isHardwareAccelerated) awaitingFirstDraw = false
        if (pendingKeys > 0 && canvas.isHardwareAccelerated) {
            drawnAt = SystemClock.uptimeMillis()
            val latency = drawnAt - pendingKeyAt
            if (latency > worstLatencyMs) worstLatencyMs = latency
            drawnKeys += pendingKeys; pendingKeys = 0; pendingKeyAt = -1
        }
    }

    companion object {
        private const val TAG = "RemoteMenu"
        // VCR OSD palette, flat colours only.
        private const val BLUE = 0xFF1122BE.toInt()
        private const val WHITE = 0xFFF2F2F2.toInt()
        private const val TITLE_BAR = 0xFFEDEDED.toInt()
        private const val DIM = 0xFF9EA6E6.toInt()
        private const val SEG_OFF = 0xFF6874D6.toInt()
        private const val SEG_OFF_SELECTED = 0xFFB0B6EE.toInt()
        private const val YELLOW = 0xFFF6DC4C.toInt()
        private const val PALE_YELLOW = 0xFFF6EBA8.toInt()
        private const val FONT = "fonts/PressStart2P-Regular.ttf"
        private val HEX_KEY = Regex("[a-fA-F0-9]{64}")
        private val ARROWS = setOf(MenuKey.UP, MenuKey.DOWN, MenuKey.LEFT, MenuKey.RIGHT)
        private fun pixelFont(ctx: Context): Typeface = try { Typeface.createFromAsset(ctx.assets, FONT) }
            catch (e: RuntimeException) { Log.w(TAG, "pixel font unavailable: ${e.message}"); Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
    }
}
