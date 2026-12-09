package com.pocaille.mediaplayer

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import com.pocaille.mediaplayer.admin.DeviceOwner
import com.pocaille.mediaplayer.background.BackgroundController
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.overlay.OverlayLayer
import com.pocaille.mediaplayer.menu.KeyComboDetector
import com.pocaille.mediaplayer.menu.MenuKey
import com.pocaille.mediaplayer.menu.RemoteMenu
import com.pocaille.mediaplayer.settings.Settings
import com.pocaille.mediaplayer.server.PlayerBridge
import com.pocaille.mediaplayer.server.ScreenCapture
import com.pocaille.mediaplayer.server.HttpError

/**
 * Screen of the player (PLAN.md 4.1): BackgroundHost (shader or video) under a FadeView (black rectangle
 * whose alpha does the fade through black), then the native-resolution overlay (T4). Menu: T7.
 * Debug stats (setting debug.showStats, T3): a small TextView in the top-left corner, above the fade,
 * refreshed twice a second from FrameStats (never drawn by the shader).
 * Light life cycle: the background is built once, then only paused/resumed (no rebuild when coming back
 * from the Wi-Fi screen). No permission request: permissions come from `adb install -g`.
 */
class MainActivity : Activity(), PlayerBridge.Endpoint {

    private val app get() = application as App
    private lateinit var container: FrameLayout
    private lateinit var backgroundHost: FrameLayout
    private lateinit var fadeView: View
    private var controller: BackgroundController? = null
    private var overlay: OverlayLayer? = null
    private var menu: RemoteMenu? = null
    private val combo = KeyComboDetector()
    private var resumed = false
    private var receiverOn = false
    private lateinit var statsView: TextView
    private val apiTick = object : Runnable {
        override fun run() {
            val c = controller ?: return
            app.player.state = c.apiState() + mapOf("identifyVisible" to (overlay?.identifying == true), "menu" to menu?.state())
            app.player.stats = c.apiStats()
            container.postDelayed(this, 250)
        }
    }
    private val statsTick = object : Runnable {
        override fun run() {
            statsView.text = controller?.statsLine().orEmpty()
            statsView.postDelayed(this, STATS_REFRESH_MS)
        }
    }
    private val settingsListener: (Settings, Settings) -> Unit = { _, new -> container.post { showStats(new.debug.showStats) } }

    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = handleBroadcast(i)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        container = FrameLayout(this).apply { setBackgroundColor(0xFF000000.toInt()) }
        backgroundHost = FrameLayout(this)
        fadeView = View(this).apply { setBackgroundColor(0xFF000000.toInt()); alpha = 1f }
        container.addView(backgroundHost, FrameLayout.LayoutParams(-1, -1))
        container.addView(fadeView, FrameLayout.LayoutParams(-1, -1))
        statsView = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0x99000000.toInt())
            typeface = Typeface.MONOSPACE; textSize = 12f; setPadding(12, 6, 12, 6); visibility = View.GONE
        }
        container.addView(statsView, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { leftMargin = 48; topMargin = 27 })
        // Firmware key-mouse mode (remote mouse key) shows a pointer that cannot move: invisible over the whole window.
        container.pointerIcon = PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)
        setContentView(container)
        handleDebug(intent)
        if (app.debuggable) {
            registerReceiver(debugReceiver, IntentFilter(ACTION_DEBUG))
            receiverOn = true
        }
        app.whenReady { b ->
            if (isDestroyed) return@whenReady
            val c = BackgroundController(this, backgroundHost, fadeView, app.settings, app.storage, app.library, app.io, b.safeMode, app.perf)
            controller = c
            val o = OverlayLayer(this, app.settings, app.storage, app.io, b.safeMode)
            overlay = o
            container.addView(o, 2, FrameLayout.LayoutParams(-1, -1))
            o.start()
            if (resumed) o.onResume()
            app.settings.addListener(settingsListener)
            showStats(app.settings.current.debug.showStats)
            if (resumed) c.onResume()
            c.start()
            menu = RemoteMenu(this, app.settings, app.storage, app.library, app.io, app.wifi, c, o::identify).also {
                container.addView(it, FrameLayout.LayoutParams(-1, -1))
                it.start()
            }
            app.player.endpoint = this
            apiTick.run()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDebug(intent)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        hideSystemUi()
        DeviceOwner.enterLockTask(this)
        controller?.onResume()
        overlay?.onResume()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        menu?.close("pause")
        combo.reset()
        controller?.onPause()
        overlay?.onPause()
    }

    override fun onDestroy() {
        container.removeCallbacks(apiTick)
        if (app.player.endpoint === this) {
            app.player.endpoint = null
            app.player.state = mapOf("ready" to false)
            app.player.stats = emptyMap()
        }
        if (receiverOn) unregisterReceiver(debugReceiver)
        app.settings.removeListener(settingsListener)
        statsView.removeCallbacks(statsTick)
        menu?.stop(); menu = null
        controller?.stop(); controller = null
        overlay?.stop(); overlay = null
        super.onDestroy()
    }

    override fun action(name: String, args: Map<*, *>): Boolean {
        val c = controller ?: throw HttpError(503, "Player is not ready")
        when (name) {
            "next" -> c.next()
            "previous" -> c.previous()
            "reload" -> { c.reload(); overlay?.reload() }
            "identify" -> overlay?.identify(args["address"] as? String ?: "Address unavailable")
            "bench" -> {
                val only = args["shaders"]?.let { value ->
                    val names = value as? List<*> ?: throw HttpError(400, "shaders must be a list of file names")
                    if (names.size !in 1..200 || names.any { it !is String || !com.pocaille.mediaplayer.settings.Defaults.isFileName(it) || !(it.endsWith(".frag") || it.endsWith(".scene")) })
                        throw HttpError(400, "Invalid shaders list")
                    names.filterIsInstance<String>()
                }
                return c.bench(only)
            }
        }
        return true
    }

    override fun capture(done: (ScreenCapture.Scene?) -> Unit) {
        val c = controller
        if (c == null || !resumed || container.width <= 0 || container.height <= 0) { done(null); return }
        c.capture captured@{ pixels ->
            if (pixels == null || isDestroyed) { pixels?.bitmap?.recycle(); done(null); return@captured }
            val layer = android.graphics.Bitmap.createBitmap(container.width, container.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(layer)
            fun draw(view: View?) {
                if (view == null || view.visibility != View.VISIBLE || view.alpha <= 0f) return
                val save = canvas.saveLayerAlpha(0f, 0f, container.width.toFloat(), container.height.toFloat(), (view.alpha * 255).toInt())
                canvas.translate(view.left.toFloat(), view.top.toFloat())
                view.draw(canvas); canvas.restoreToCount(save)
            }
            draw(fadeView); draw(overlay); draw(statsView); draw(menu)
            done(ScreenCapture.Scene(pixels, layer))
        }
    }

    private fun showStats(on: Boolean) {
        statsView.removeCallbacks(statsTick)
        statsView.visibility = if (on) View.VISIBLE else View.GONE
        if (on) statsTick.run()
    }

    /** The only key entry point: no default Android action, focus navigation or volume popup.
     * adb shell input keyevent is delivered here exactly like the infrared remote. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val m = menu
        val o = overlay
        if (o?.identifying == true && m?.isOpen != true) {
            // Address screen: only OK (or BACK) closes it; every other key does nothing.
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && event.keyCode in CLOSE_IDENTIFY) o.hideIdentify()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val digit = (event.keyCode - KeyEvent.KEYCODE_0).takeIf { it in 0..9 }
            if (m?.isOpen == true) {
                val key = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> MenuKey.UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> MenuKey.DOWN
                    KeyEvent.KEYCODE_DPAD_LEFT -> MenuKey.LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> MenuKey.RIGHT
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> MenuKey.OK
                    KeyEvent.KEYCODE_BACK -> MenuKey.BACK
                    else -> MenuKey.OTHER
                }
                m.key(key, digit, event.eventTime, event.repeatCount > 0)
            } else {
                combo.code = app.settings.current.menuCode
                if (combo.key(if (event.repeatCount == 0) digit else null, SystemClock.uptimeMillis())) m?.open(event.eventTime)
            }
        } else if (event.action == KeyEvent.ACTION_UP && m?.isOpen == true) m.touch()
        return true
    }

    /** Mouse / pointer events from the firmware key-mouse mode do nothing. */
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = true

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    /**
     * Debug actions (debuggable build only), for the T1 checks over adb:
     *   am start -n com.pocaille.mediaplayer/.MainActivity --ez debug_crash true
     *   am start -n com.pocaille.mediaplayer/.MainActivity --ez debug_clear_crashes true
     */
    private fun handleDebug(i: Intent?) {
        if (i == null || !app.debuggable) return
        if (i.getBooleanExtra(EXTRA_CLEAR, false)) {
            i.removeExtra(EXTRA_CLEAR)
            app.io.execute { app.crashGuard.clear() }
        }
        if (i.getBooleanExtra(EXTRA_CRASH, false)) {
            i.removeExtra(EXTRA_CRASH)
            Log.w(TAG, "debug_crash requested")
            container.post { throw IllegalStateException("debug_crash requested over adb") }
        }
    }

    /**
     * Background debug actions (debuggable build only, until the HTTP server of T5), all optional extras:
     *   am broadcast -a com.pocaille.mediaplayer.DEBUG -p com.pocaille.mediaplayer
     *     --es file plasma.frag                  mode shader with that file
     *     --es playlist a.frag,b.frag,c.frag     mode playlist with those items
     *     --es mode shader|video|playlist        --ei interval 10   --ei fade 600   --ez shuffle true
     *     --es step 640x360                      render.maxStep     --es minstep 480x270   render.minStep
     *     --ez adaptive false                    render.adaptive    --ez stats true        debug.showStats
     *     --es level 320x180[@30]                the shown shader starts again at that level (T3 checks)
     *     --es cmd next|previous|reload|status
     *     --es cmd bench [--es shaders a.frag,b.frag]   offscreen bench, logs/bench.json + bench.md
     * Settings extras go through SettingsStore (validated, saved, applied at once by the listener).
     */
    private fun handleBroadcast(i: Intent) {
        val c = controller ?: return Log.w(TAG, "debug broadcast before the player is ready")
        val keys = (listOf("file", "videoFile", "playlist", "mode", "interval", "fade", "shuffle", "step", "minstep", "adaptive", "stats") + OVERLAY_EXTRAS).filter(i::hasExtra)
        if (keys.isNotEmpty()) {
            if (keys.any { it in OVERLAY_EXTRAS }) Log.i(TAG, "overlay request: uptimeMs=${SystemClock.uptimeMillis()}")
            Log.i(TAG, "debug settings: " + keys.joinToString { "$it=${i.extras?.get(it)}" })
            app.settings.update("debug") { s -> withDebugExtras(s, i) }
        }
        when (val cmd = i.getStringExtra("cmd")) {
            null -> {}
            "next" -> c.next()
            "previous" -> c.previous()
            "reload" -> c.reload()
            "status" -> c.status()
            "overlay-status" -> overlay?.status()
            "menu-status" -> menu?.status()
            "bench" -> c.bench(i.getStringExtra("shaders")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() })
            else -> Log.w(TAG, "debug: unknown cmd $cmd")
        }
        i.getStringExtra("level")?.let { c.forceLevel(it) }
    }

    private fun withDebugExtras(s: Settings, i: Intent): Settings {
        var b = s.background
        var pl = b.playlist
        i.getStringExtra("file")?.let { b = b.copy(mode = "shader", shader = Settings.ShaderRef(it)) }
        i.getStringExtra("playlist")?.let { list ->
            pl = pl.copy(items = list.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { Settings.PlaylistItem.File(it) })
            b = b.copy(mode = "playlist")
        }
        i.getStringExtra("mode")?.let { b = b.copy(mode = it) }
        i.getStringExtra("videoFile")?.let { b = b.copy(video = b.video.copy(file = it)) }
        if (i.hasExtra("interval")) pl = pl.copy(intervalSec = i.getIntExtra("interval", pl.intervalSec))
        if (i.hasExtra("fade")) pl = pl.copy(fadeMs = i.getIntExtra("fade", pl.fadeMs))
        if (i.hasExtra("shuffle")) pl = pl.copy(shuffle = i.getBooleanExtra("shuffle", pl.shuffle))
        var render = i.getStringExtra("step")?.let { s.render.copy(maxStep = it) } ?: s.render
        i.getStringExtra("minstep")?.let { render = render.copy(minStep = it) }
        if (i.hasExtra("adaptive")) render = render.copy(adaptive = i.getBooleanExtra("adaptive", render.adaptive))
        val debug = if (i.hasExtra("stats")) s.debug.copy(showStats = i.getBooleanExtra("stats", s.debug.showStats)) else s.debug
        return withOverlayExtras(s.copy(background = b.copy(playlist = pl), render = render, debug = debug), i)
    }

    private fun withOverlayExtras(s: Settings, i: Intent): Settings {
        var t = s.text
        var im = s.image
        i.getStringExtra("text")?.let { t = t.copy(enabled = true, source = "fixed", fixed = it) }
        i.getStringExtra("textFiles")?.let { files ->
            t = t.copy(enabled = true, source = "list", listFiles = files.split(',').map { it.trim() }.filter { it.isNotEmpty() })
        }
        i.getStringExtra("textSource")?.let { t = t.copy(source = it) }
        if (i.hasExtra("textEnabled")) t = t.copy(enabled = i.getBooleanExtra("textEnabled", t.enabled))
        if (i.hasExtra("textInterval")) t = t.copy(intervalSec = i.getIntExtra("textInterval", t.intervalSec))
        if (i.hasExtra("textShuffle")) t = t.copy(shuffle = i.getBooleanExtra("textShuffle", t.shuffle))
        i.getStringExtra("textFont")?.let { t = t.copy(font = it) }
        i.getStringExtra("textAnchor")?.let { t = t.copy(anchor = it) }
        i.getStringExtra("textColor")?.let { t = t.copy(color = it) }
        if (i.hasExtra("textSize")) t = t.copy(sizePct = i.getFloatExtra("textSize", t.sizePct))
        if (i.hasExtra("textOpacity")) t = t.copy(opacity = i.getFloatExtra("textOpacity", t.opacity))
        if (i.hasExtra("textOutline")) t = t.copy(outline = i.getBooleanExtra("textOutline", t.outline))
        t = t.copy(offsetPct = Settings.Pct2(i.getFloatExtra("textX", t.offsetPct.x), i.getFloatExtra("textY", t.offsetPct.y)))
        i.getStringExtra("image")?.let { im = im.copy(enabled = true, file = it) }
        if (i.hasExtra("imageEnabled")) im = im.copy(enabled = i.getBooleanExtra("imageEnabled", im.enabled))
        i.getStringExtra("imageAnchor")?.let { im = im.copy(anchor = it) }
        if (i.hasExtra("imageScale")) im = im.copy(scalePct = i.getFloatExtra("imageScale", im.scalePct))
        if (i.hasExtra("imageOpacity")) im = im.copy(opacity = i.getFloatExtra("imageOpacity", im.opacity))
        im = im.copy(offsetPct = Settings.Pct2(i.getFloatExtra("imageX", im.offsetPct.x), i.getFloatExtra("imageY", im.offsetPct.y)))
        val margin = s.output.safeMarginPct
        return s.copy(text = t, image = im, output = s.output.copy(safeMarginPct = Settings.Pct2(
            i.getFloatExtra("safeX", margin.x), i.getFloatExtra("safeY", margin.y))))
    }

    companion object {
        private const val TAG = "Main"
        private val CLOSE_IDENTIFY = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK)
        const val ACTION_DEBUG = "com.pocaille.mediaplayer.DEBUG"
        const val EXTRA_CRASH = "debug_crash"
        const val EXTRA_CLEAR = "debug_clear_crashes"
        const val STATS_REFRESH_MS = 500L
        private val OVERLAY_EXTRAS = listOf("text", "textFiles", "textSource", "textEnabled", "textInterval", "textShuffle",
            "textFont", "textSize", "textColor", "textOpacity", "textAnchor", "textX", "textY", "textOutline",
            "image", "imageEnabled", "imageScale", "imageOpacity", "imageAnchor", "imageX", "imageY", "safeX", "safeY")
    }
}
