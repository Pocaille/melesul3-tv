package com.pocaille.mediaplayer.background

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import com.pocaille.mediaplayer.background.scenes.Scenes
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.render.AdaptiveResolution
import com.pocaille.mediaplayer.render.Filter
import com.pocaille.mediaplayer.render.PerfCache
import com.pocaille.mediaplayer.render.ResolutionStep
import com.pocaille.mediaplayer.render.ShaderBench
import com.pocaille.mediaplayer.menu.MenuResolution
import com.pocaille.mediaplayer.settings.SettingsJson
import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import com.pocaille.mediaplayer.settings.SettingsStore
import java.io.File
import java.util.concurrent.Executor
import kotlin.math.abs

/**
 * Chooses and changes the background (PLAN.md 4.1, 4.4): shader, video or playlist, from the settings.
 * Every change goes through the black: FadeView up (fadeMs), files read on the io thread, next shader
 * compiled while the screen is black, two frames drawn, FadeView down (fadeMs). A shader that is missing or
 * does not build shows the test pattern; in a playlist it is skipped (one try) and the next item is taken
 * while still black. Settings changes apply at once (listener). UI thread only.
 * T3: each shader gets an AdaptiveResolution fed with the 60-frame windows of its frames (fades left out);
 * its level starts from perf.json (PerfCache) and goes back there once proven. Bench mode: cmd bench.
 */
class BackgroundController(
    private val ctx: Context,
    private val host: ViewGroup,
    private val fade: View,
    private val store: SettingsStore,
    private val storage: Storage,
    private val library: ShaderLibrary,
    private val io: Executor,
    private val safeMode: Boolean,
    private val perf: PerfCache,
) {
    private val ui = Handler(Looper.getMainLooper())
    private var bg: Background? = null
    private var shown: BackgroundSpec? = null
    private var playlist: Playlist? = null
    private var playlistKey: Pair<List<Settings.PlaylistItem>, Boolean>? = null
    private var gen = 0                       // bumped by every show and every load: stale callbacks are ignored
    private var transitioning = false
    private var resumed = false
    private var started = false
    private var loadStartMs = 0L
    private var adaptive: AdaptiveResolution? = null
    private var adaptiveName = ""
    private var adaptiveSig: String? = null
    private var forcedStart: AdaptiveResolution.Level? = null
    private var benching = false
    private var dipping = false
    private var menuOpen = false
    private var revealedGen = -1
    /** Shader read during the fade out of show(), used by load() if it is the one asked. */
    private var preloaded: Pair<BackgroundSpec, ShaderLibrary.Loaded>? = null

    /** Native menu owns a temporary GPU budget; normal adaptive state/cache remain untouched. */
    fun setMenuOpen(open: Boolean) {
        if (menuOpen == open) return
        menuOpen = open
        syncMenuLevel()
    }

    private fun syncMenuLevel() {
        val sb = bg as? ShaderBackground ?: return
        val a = adaptive ?: return
        if (transitioning || dipping || benching) return
        if (menuOpen && sb.current != a.level) return // Keep the reserved rung until close; no menu-time oscillation.
        val desired = if (menuOpen) MenuResolution.level(a.level, sb.stats?.snapshot?.window, a.floor) else a.level
        if (desired != sb.current) {
            Log.i(TAG, "menu budget: ${sb.current.id} -> ${desired.id} open=$menuOpen (temporary, not cached)")
            sb.setLevel(desired)
        }
    }

    private val listener: (Settings, Settings) -> Unit = { old, new -> ui.post { onSettings(old, new) } }
    private val advance = Runnable { next("timer") }

    private val inPlaylist get() = playlist != null

    fun start() {
        if (started) return
        started = true
        cancelFade(); applyBlack(1f)
        store.addListener(listener)
        // perf.json is loaded by App before "ready"; the first shader is read before any scan of the folder
        // (the menu and the HTTP library scan it right after: 0.2 s less before the first image).
        apply(store.current, "start")
    }

    fun stop() {
        store.removeListener(listener)
        ui.removeCallbacksAndMessages(null)
        cancelFade()
        gen++
        bg?.detach(); bg = null; shown = null
        menuOpen = false
        started = false
    }

    fun onPause() { resumed = false; ui.removeCallbacks(advance); bg?.onPause() }

    fun onResume() {
        resumed = true
        bg?.onResume()
        if (!transitioning) schedule()
    }

    fun next(reason: String = "next") {
        val pl = playlist ?: return Log.i(TAG, "$reason: not in playlist mode")
        val n = pl.next() ?: return Log.w(TAG, "$reason: nothing playable in the playlist")
        show(BackgroundSpec.ofFile(n), reason)
    }

    fun previous() {
        val pl = playlist ?: return Log.i(TAG, "previous: not in playlist mode")
        val n = pl.previous() ?: return Log.w(TAG, "previous: nothing playable in the playlist")
        show(BackgroundSpec.ofFile(n), "previous")
    }

    /** Reads the shader folder and the shown file again; failed playlist items get one more try. */
    fun reload() {
        io.execute { library.scan() }
        playlist?.clearFailed()
        val s = shown
        if (s != null) show(s, "reload", force = true) else apply(store.current, "reload")
    }

    /** Debug: the shown shader starts again from `level` (e.g. 320x180, 320x180@30), as if remembered. */
    fun forceLevel(id: String) {
        val half = id.endsWith("@30")
        val step = ResolutionStep.of(id.removeSuffix("@30")) ?: return Log.w(TAG, "level $id: not a step")
        forcedStart = AdaptiveResolution.Level(step, half)
        Log.i(TAG, "level $id forced for the next start of ${shown?.label}")
        shown?.let { show(it, "level forced", force = true) }
    }

    /** One line for the debug view (PLAN.md 5.4): fps, step, missed frames, class. */
    fun statsLine(): String {
        (bg as? VideoBackground)?.let { v ->
            val c = v.counters()
            return "video %.1f fps  lost %d  seams %d (lost %d)  vol %d%%".format(java.util.Locale.ROOT, (c["fps"] as? Double) ?: 0.0,
                c["lost"], c["seams"], c["seamLost"], Math.round(v.volumeNow * 100))
        }
        val sb = bg as? ShaderBackground ?: return ""
        val snap = sb.stats?.snapshot ?: return ""
        val a = adaptive
        val fps = snap.window?.fps ?: 0.0
        return "%.1f fps  %s  missed %d (%.1f%%)%s".format(java.util.Locale.ROOT, fps, sb.current.id, snap.missed, snap.missedPct,
            if (a == null || !a.enabled) "  fixed" else "  ${a.perfClass.id}" + if (a.inTrial) "  trial" else "")
    }

    /** UI thread, RAM only. MainActivity publishes these maps for the HTTP workers. */
    fun apiState(): Map<String, Any?> = mapOf("ready" to started, "background" to shown?.label,
        "mode" to store.current.background.mode, "transitioning" to transitioning, "benching" to benching,
        "fps" to ((bg as? ShaderBackground)?.stats?.snapshot?.window?.fps),
        "step" to ((bg as? ShaderBackground)?.current?.id), "class" to if (bg is ShaderBackground) adaptive?.perfClass?.id else null,
        "normalStep" to adaptive?.level?.id, "menuBudget" to menuOpen, "video" to (bg as? VideoBackground)?.counters())

    fun apiStats(): Map<String, Any?> {
        (bg as? VideoBackground)?.let { v -> return mapOf("background" to shown?.label, "sampledAtUptimeMs" to SystemClock.uptimeMillis(), "video" to v.counters()) }
        val snap = (bg as? ShaderBackground)?.stats?.snapshot
        val w = snap?.window
        return mapOf("background" to shown?.label, "sampledAtUptimeMs" to SystemClock.uptimeMillis(),
            "step" to snap?.step, "targetFps" to snap?.let { if (it.halfRate) 30 else 60 },
            "fps" to w?.fps, "meanMs" to w?.meanMs, "maxMs" to w?.maxMs,
            "frames" to snap?.frames, "missed" to snap?.missed, "missedPct" to snap?.missedPct, "ignored" to snap?.ignored,
            "window" to w?.let { mapOf("frames" to it.frames, "seconds" to it.seconds, "missed" to it.missed, "missedPct" to it.missedPct) })
    }

    fun capture(done: (com.pocaille.mediaplayer.server.ScreenCapture.Background?) -> Unit) {
        when (val current = bg) {
            is ShaderBackground -> current.capture(done)
            is VideoBackground -> current.capture(done)
            else -> done(null)
        }
    }

    /**
     * Bench mode (PLAN.md 5.4): the background is paused in the black, every shader of the library (or of
     * `only`) is drawn offscreen at each step (ShaderBench), results in logs/bench.json and logs/bench.md.
     */
    fun bench(only: List<String>?): Boolean {
        if (benching || transitioning) { Log.w(TAG, "bench: busy (transition or bench running), try again"); return false }
        benching = true; transitioning = true; manualFade = false
        ui.removeCallbacks(advance)
        (bg as? ShaderBackground)?.setCounting(false)
        Log.i(TAG, "bench: start")
        fadeTo(1f) {
            io.execute {
                val names = only ?: library.scan().map { it.name }
                val items = names.map { n -> library.load(n).let { ShaderBench.Item(it.name, it.source, it.meta, it.scene?.create) } }
                ui.post {
                    bg?.onPause()
                    Thread({
                        val t0 = SystemClock.uptimeMillis()
                        val results = try {
                            ShaderBench.run(items) { r -> Log.i(TAG, "bench $r") }
                        } catch (e: Exception) {
                            Log.e(TAG, "bench failed", e); emptyList()
                        }
                        val secs = (SystemClock.uptimeMillis() - t0) / 1000.0
                        io.execute { writeBench(results, secs) }
                        ui.post { benchDone() }
                    }, "mp-bench").start()
                }
            }
        }
        return true
    }

    private fun benchDone() {
        benching = false
        if (!started) return
        if (resumed) bg?.onResume()
        ui.postDelayed({
            transitioning = false
            fadeTo(0f) { if (!transitioning) { (bg as? ShaderBackground)?.setCounting(true); syncMenuLevel(); schedule() } }
        }, 300)
    }

    /** io thread. */
    private fun writeBench(results: List<ShaderBench.Result>, secs: Double) {
        val json = linkedMapOf<String, Any?>(
            "method" to "pbuffer context, one FBO per step, ${ShaderBench.WARMUP} warm-up frames then ${ShaderBench.FRAMES} frames, glFinish before and after each, median",
            "frames" to ShaderBench.FRAMES, "seconds" to secs,
            "results" to results.map { r ->
                linkedMapOf("name" to r.name, "maxStep" to r.maxStep.id,
                    "ms" to r.msPerStep.entries.associateTo(LinkedHashMap()) { it.key.id to it.value },
                    "class" to r.perfClass?.id, "advised" to r.advised, "error" to r.error)
            })
        try {
            File(storage.logsDir, "bench.json").writeText(SettingsJson.write(json))
            File(storage.logsDir, "bench.md").writeText(ShaderBench.markdown(results))
            Log.i(TAG, "bench done: ${results.size} shaders in %.1f s, logs/bench.json".format(java.util.Locale.ROOT, secs))
        } catch (e: Exception) {
            Log.e(TAG, "bench: results not written", e)
        }
    }

    fun status() {
        val pl = playlist
        Log.i(TAG, "status: mode=${store.current.background.mode} shown=${shown?.label} safeMode=$safeMode " +
            "transitioning=$transitioning playlist=${pl?.items}" + (pl?.let { " skipped=${it.items.filter(it::isFailed)}" } ?: ""))
        (bg as? VideoBackground)?.let { Log.i(TAG, "status video: ${it.counters()}") }
        io.execute {
            library.entries.forEach { e -> Log.i(TAG, "  ${e.name} \"${e.meta.title}\" ${e.origin} loop=${e.meta.loopSeconds}s ${e.meta.filter.id} max=${e.meta.maxStep.id}" + (e.error?.let { " ERROR" } ?: "")) }
        }
    }

    // ------------------------------------------------------------------ settings

    private fun apply(s: Settings, reason: String) {
        val b = s.background
        if (safeMode) {
            playlist = null
            return show(BackgroundSpec.Frag(Defaults.DEFAULT_SHADER), "$reason, safe mode")
        }
        when (b.mode) {
            "playlist" -> {
                val key = b.playlist.items to b.playlist.shuffle
                if (playlist == null || key != playlistKey) {
                    val files = b.playlist.items.map {
                        when (it) {
                            is Settings.PlaylistItem.File -> it.file
                            is Settings.PlaylistItem.Scene -> Scenes.fileOf(it.id)
                        }
                    }
                    playlist = Playlist(files, b.playlist.shuffle)
                    playlistKey = key
                    Log.i(TAG, "playlist: ${files.size} items, ${if (b.playlist.shuffle) "shuffle" else "in order"}, ${b.playlist.intervalSec} s")
                }
                val first = playlist!!.next()
                if (first == null) {
                    Log.w(TAG, "nothing playable for mode playlist, default shader")
                    show(BackgroundSpec.Frag(Defaults.DEFAULT_SHADER), reason)
                } else show(BackgroundSpec.ofFile(first), reason)
            }
            "video" -> { playlist = null; show(BackgroundSpec.Video(b.video.file), reason) }
            else -> { playlist = null; show(BackgroundSpec.ofShader(b.shader.file), reason) }
        }
    }

    private fun onSettings(old: Settings, new: Settings) {
        if (!started) return
        if (safeMode) return Log.i(TAG, "settings changed, ignored in safe mode")
        val o = old.background
        val n = new.background
        val changed = o.mode != n.mode || when (n.mode) {
            "shader" -> o.shader != n.shader
            "video" -> o.video.file != n.video.file
            else -> o.playlist.items != n.playlist.items || o.playlist.shuffle != n.playlist.shuffle
        }
        when {
            changed -> apply(new, "settings")
            old.render != new.render -> shown?.let { show(it, "render settings", force = true) }
            o.playlist.intervalSec != n.playlist.intervalSec && !transitioning -> { ui.removeCallbacks(advance); schedule() }
        }
        bg?.onSettings(old, new)
    }

    // ------------------------------------------------------------------ transition

    private fun show(spec: BackgroundSpec, reason: String, force: Boolean = false) {
        ui.removeCallbacks(advance)
        val manual = reason in MANUAL_REASONS
        if (!force && spec == shown && !transitioning) {
            Log.i(TAG, "${spec.label} already shown ($reason)")
            return schedule()
        }
        val g = ++gen
        transitioning = true
        dipping = false
        manualFade = manual
        (bg as? ShaderBackground)?.setCounting(false)
        Log.i(TAG, "transition to ${spec.label} ($reason)")
        // The file is read while the screen fades out: once black, only the compile is left.
        preloaded = null
        if (spec !is BackgroundSpec.Video && black < 1f) io.execute {
            val l = library.load(spec.label)
            ui.post { if (g == gen) preloaded = spec to l }
        }
        fadeTo(1f) { if (g == gen) load(spec, inPlaylist) }
    }

    private fun load(spec: BackgroundSpec, fromPlaylist: Boolean) {
        val g = ++gen
        loadStartMs = SystemClock.uptimeMillis()
        val ready = preloaded?.takeIf { it.first == spec }?.second
        preloaded = null
        when (spec) {
            is BackgroundSpec.Frag, is BackgroundSpec.Scene -> if (ready != null) swapShader(spec, ready, g, fromPlaylist) else io.execute {
                val l = library.load(spec.label)
                ui.post { if (g == gen) swapShader(spec, l, g, fromPlaylist) }
            }
            is BackgroundSpec.Video -> io.execute {
                val f = storage.video(spec.file)
                ui.post {
                    if (g != gen) return@post
                    if (f != null) swapVideo(spec, f, g, fromPlaylist) else failed(spec, "file missing", fromPlaylist)
                }
            }
        }
        val timeout = if (spec is BackgroundSpec.Video) VIDEO_READY_TIMEOUT_MS else READY_TIMEOUT_MS
        ui.postDelayed({
            if (g != gen || !transitioning || revealedGen == g) return@postDelayed
            val v = bg as? VideoBackground
            // A video without a frame: codec refused or no video track (ExoPlayer then plays the sound alone, no error).
            if (spec is BackgroundSpec.Video && v != null && !v.rendered) {
                Log.w(TAG, "${spec.label}: no video frame after $timeout ms")
                bg = null; v.detach()
                return@postDelayed failed(spec, "no video frame", fromPlaylist)
            }
            Log.w(TAG, "${spec.label}: no frame after $timeout ms, fade in anyway"); reveal(spec, g)
        }, timeout)
    }

    /** Still black: next playlist item, or the fallback of the mode. */
    private fun failed(spec: BackgroundSpec, why: String, fromPlaylist: Boolean) {
        val pl = playlist
        if (fromPlaylist && pl != null) {
            pl.markFailed(spec.label)
            Log.w(TAG, "playlist: ${spec.label} skipped ($why)")
            val n = pl.next()
            if (n != null) return load(BackgroundSpec.ofFile(n), true)
            Log.w(TAG, "nothing playable in the playlist, default shader")
            return load(BackgroundSpec.Frag(Defaults.DEFAULT_SHADER), false)
        }
        if (spec is BackgroundSpec.Video) Log.w(TAG, "nothing playable for mode video, default shader")
        load(BackgroundSpec.Frag(Defaults.DEFAULT_SHADER), false)
    }

    private fun swapShader(spec: BackgroundSpec, l: ShaderLibrary.Loaded, g: Int, fromPlaylist: Boolean) {
        val s = store.current
        val top = (ResolutionStep.of(s.render.maxStep) ?: ResolutionStep.S960).min(l.meta.maxStep)
        val floor = ResolutionStep.of(s.render.minStep) ?: ResolutionStep.S320
        val filter = Filter.of(s.render.filter) ?: l.meta.filter
        val sig = l.signature
        val cached = sig?.let { perf.get(l.name, it) }
        val forced = forcedStart.also { forcedStart = null }
        val a = AdaptiveResolution(top, floor, forced ?: cached?.level, cached?.waitSec ?: AdaptiveResolution.BASE_WAIT_SEC,
            enabled = s.render.adaptive && l.playable)
        adaptive = a; adaptiveName = l.name; adaptiveSig = sig
        val from = when { forced != null -> "forced"; cached != null -> "remembered, ${cached.perfClass.id}"; else -> "top" }
        val sb = bg as? ShaderBackground ?: ShaderBackground(ctx, a.level.step).also { swapIn(it) }
        sb.onHitch = { lost, f, t, _ -> if (lost > HITCH_LIMIT_FRAMES) Log.w(TAG, "step change $f -> $t lost $lost frames (> $HITCH_LIMIT_FRAMES)") }
        Log.i(TAG, "show shader ${l.name} (${l.origin ?: "MISSING"}) at ${a.level.id} ($from${if (a.enabled) "" else ", adaptive off"}), " +
            "\"${l.meta.title}\", loop ${l.meta.loopSeconds} s, ${filter.id}")
        val start = if (menuOpen) MenuResolution.level(a.level, null, a.floor) else a.level
        sb.play(l, start, filter,
            built = { error -> if (g == gen) built(spec, l, error, fromPlaylist) },
            ready = { reveal(spec, g) },
            windows = { w -> onWindow(sb, a, w) })
    }

    /** A 60-frame window of the shown shader (fades excluded): adaptive decision, perf.json kept up to date. */
    private fun onWindow(sb: ShaderBackground, a: AdaptiveResolution, w: com.pocaille.mediaplayer.render.FrameStats.Window) {
        if (a !== adaptive || bg !== sb || transitioning || dipping || benching) return
        if (menuOpen) { syncMenuLevel(); return }
        val wasStuck = a.stuck
        val c = a.onWindow(w)
        if (a.stuck && !wasStuck) Log.w(TAG, "adaptive $adaptiveName: still late at ${a.level.id} on the floor, nothing left to lower (heavy)")
        if (c != null) {
            Log.i(TAG, "adaptive $adaptiveName: ${c.from.id} -> ${c.to.id} (${c.reason})${if (c.trial) "" else ", class ${a.perfClass.id}"}")
            applyLevel(sb, c)
        }
        val sig = adaptiveSig
        if (a.enabled && sig != null && !a.inTrial) {
            perf.put(adaptiveName, PerfCache.Entry(sig, a.settled.step, a.settled.halfRate, a.perfClass, a.waitSec))
        }
    }

    /**
     * Path A recreates the surface on a step change: measured on the box, 2 frames lost going up and 5 to 6
     * going down from a slow step (TESTS.md T3), more than HITCH_LIMIT_FRAMES. So a step change is done in a
     * short dip through black: fade out (DIP_MS), resize, first frame at the new size, fade in (DIP_MS).
     * A change of frame rate alone (30 fps on the floor) needs no new surface and is done at once.
     */
    private fun applyLevel(sb: ShaderBackground, c: AdaptiveResolution.Change) {
        if (!STEP_CHANGE_IN_BLACK || c.from.step == c.to.step) { sb.setLevel(c.to); return }
        val g = gen
        dipping = true
        sb.setCounting(false)
        Log.i(TAG, "step change ${c.from.id} -> ${c.to.id} in a dip through black")
        var back = false
        val fadeBack = Runnable {
            if (back) return@Runnable
            back = true
            if (g != gen) { dipping = false; return@Runnable }
            fadeTo(0f, DIP_MS) { dipping = false; if (g == gen && !transitioning) { sb.setCounting(true); syncMenuLevel() } }
        }
        fadeTo(1f, DIP_MS) {
            if (g != gen) { dipping = false; return@fadeTo }
            sb.onResizedOnce = { ui.postDelayed(fadeBack, DIP_AFTER_RESIZE_MS) }
            sb.setLevel(c.to)
            ui.postDelayed(fadeBack, DIP_MAX_HOLD_MS)   // never stay black if no resize comes
        }
    }

    private fun built(spec: BackgroundSpec, l: ShaderLibrary.Loaded, error: String?, fromPlaylist: Boolean) {
        library.recordResult(l.name, error)
        if (error == null) return
        if (fromPlaylist) failed(spec, if (!l.playable) "file missing" else "does not compile", true)
        else Log.w(TAG, "test pattern shown instead of ${l.name}")
    }

    private fun swapVideo(spec: BackgroundSpec, f: File, g: Int, fromPlaylist: Boolean) {
        var v: VideoBackground? = null
        v = VideoBackground(ctx, f, store.current.background.video.volume,
            onReady = { reveal(spec, g) },
            onError = { if (bg === v) videoError(spec, f, g, fromPlaylist) })
        swapIn(v)
        Log.i(TAG, "show video ${f.name}")
    }

    /** While black: like a missing file. Once shown (file removed or damaged mid-play): through the black. */
    private fun videoError(spec: BackgroundSpec, f: File, g: Int, fromPlaylist: Boolean) {
        if (g == gen && transitioning) return failed(spec, "video error", fromPlaylist)
        val pl = playlist
        if (fromPlaylist && pl != null) {
            pl.markFailed(spec.label)
            Log.e(TAG, "video error on ${f.name}, playlist: skipped, next item")
            pl.next()?.let { return show(BackgroundSpec.ofFile(it), "video error") }
        }
        Log.e(TAG, "video error on ${f.name}, default shader")
        show(BackgroundSpec.Frag(Defaults.DEFAULT_SHADER), "video error")
    }

    private fun swapIn(b: Background) {
        bg?.detach()
        b.attach(host)
        if (!resumed) b.onPause()
        bg = b
        applyBlack(black)   // hand the current fade level over to the new background
    }

    private fun reveal(spec: BackgroundSpec, g: Int) {
        if (g != gen || !transitioning || revealedGen == g) return
        revealedGen = g
        shown = spec
        Log.i(TAG, "switch to ${spec.label}: ready in ${SystemClock.uptimeMillis() - loadStartMs} ms (fade excluded)")
        fadeTo(0f) { if (g == gen) {
            transitioning = false
            syncMenuLevel()
            Log.i(TAG, "HTTP background visible: uptimeMs=${SystemClock.uptimeMillis()} file=${spec.label}")
            (bg as? ShaderBackground)?.setCounting(true); (bg as? VideoBackground)?.startCounting(); schedule()
        } }
    }

    private fun schedule() {
        ui.removeCallbacks(advance)
        if (playlist == null || !resumed || !started) return
        ui.postDelayed(advance, store.current.background.playlist.intervalSec * 1000L)
    }

    /** Current fade level (0 = background visible, 1 = black), whoever draws it. */
    private var black = 1f
    private var fader: ValueAnimator? = null

    /** Shader shown: the GL thread draws the black (cheap, at the shader's step); otherwise (video, no frame
     *  yet) the black View covers the screen. The GL side gets the same level so a hand-over never flashes. */
    private fun applyBlack(v: Float) {
        black = v
        val sb = bg as? ShaderBackground
        sb?.setBlack(v)
        fade.alpha = if (sb != null && sb.gpuFadeReady) 0f else v
    }

    private fun cancelFade() { fader?.cancel(); fader = null; fade.animate().cancel() }

    /** True while a transition started by hand (menu, panel, API) runs: it uses the short manualFadeMs (never above playlist.fadeMs: 0 there means no fade at all). */
    private var manualFade = false

    private fun fadeTo(alpha: Float, fullMs: Int = -1, end: () -> Unit) {
        cancelFade()
        val bgs = store.current.background
        val full = if (fullMs >= 0) fullMs else if (manualFade) minOf(bgs.manualFadeMs, bgs.playlist.fadeMs) else bgs.playlist.fadeMs
        val ms = (full * abs(black - alpha)).toLong()
        if (ms <= 0L) { applyBlack(alpha); end(); return }
        fader = ValueAnimator.ofFloat(black, alpha).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener { applyBlack(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) { fader = null; applyBlack(alpha); end() } }
            })
            start()
        }
    }

    companion object {
        private const val TAG = "Background"
        /** Reasons of show() that come from Jérôme (settings changed by menu, panel or API; next/previous by API or key). */
        private val MANUAL_REASONS = setOf("settings", "next", "previous")
        const val READY_TIMEOUT_MS = 3000L
        /** First 1080p frame measured at 2.4 s after the load on the box (decoder start): more room before giving up. */
        const val VIDEO_READY_TIMEOUT_MS = 8000L
        /** A step change that loses more frames than this is done in the black (PLAN.md T3, point 5). */
        const val HITCH_LIMIT_FRAMES = 3
        const val STEP_CHANGE_IN_BLACK = true
        const val DIP_MS = 150
        const val DIP_AFTER_RESIZE_MS = 50L
        const val DIP_MAX_HOLD_MS = 600L
    }
}
