package com.pocaille.mediaplayer.hwtest

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Hardware test app (T0). One activity, driven by adb:
 *   am start -S -n com.pocaille.mediaplayer.hwtest/.HwTestActivity --es mode <mode> [extras]
 * Modes: info, bench (on screen), benchoff (pure GPU, FBO), band, scale, overlay, endurance, video, wifiopen, wifiadd, alias, keys (default).
 * Every mode writes its result as JSON in /sdcard/MediaPlayer/hwtest/.
 */
class HwTestActivity : Activity(), GlRunner.Listener {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private var glView: GLSurfaceView? = null
    private var player: ExoPlayer? = null
    private var mode = "keys"
    private var tag = "keys"
    private var secs = 10
    private var started = 0L
    private val wifiEvents = JSONArray()
    private val windows = JSONArray()
    private var keysView: TextView? = null
    private val keyLines = ArrayDeque<String>()
    private var lastMouseLog = 0L
    private val keysLog by lazy { File(Out.base, "keys.log") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stopAll()
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        glView?.onResume()
        if (mode == "wifiopen") wifiEvent("resume")
    }

    override fun onPause() {
        super.onPause()
        glView?.onPause()
        if (mode == "wifiopen") wifiEvent("pause")
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    private fun stopAll() {
        main.removeCallbacksAndMessages(null)
        player?.release(); player = null
        glView?.onPause(); glView = null
        root.removeAllViews()
    }

    private fun display(): Pair<Int, Int> {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    // ------------------------------------------------------------------ dispatch

    private fun handle(i: Intent) {
        mode = i.getStringExtra("mode") ?: "keys"
        tag = i.getStringExtra("tag") ?: mode
        secs = i.getIntExtra("secs", 10)
        started = SystemClock.elapsedRealtime()
        while (windows.length() > 0) windows.remove(0)
        while (wifiEvents.length() > 0) wifiEvents.remove(0)
        val w = i.getIntExtra("w", 640)
        val h = i.getIntExtra("h", 360)
        val path = (i.getStringExtra("path") ?: "A")[0]
        val nearest = i.getStringExtra("filter") != "linear"
        val overlay = i.getStringExtra("overlay") == "on"
        Log.i(Out.TAG, "mode=$mode tag=$tag secs=$secs ${w}x$h path=$path overlay=$overlay")
        when (mode) {
            "info" -> runInfo()
            "bench" -> startGl(benchSteps(i), windowMs = 0L, overlay = false)
            "benchoff" -> runOffscreenBench(i)
            "band" -> { startGl(listOf(show("band", 1920, 1080, 'A', true, false)), 0L, false); addBandLabels() }
            "scale" -> { startGl(listOf(show("scale", w, h, path, nearest, false)), 0L, false); addLabel("scale test: path $path, ${w}x$h, ${if (nearest) "nearest" else "linear"}") }
            "overlay" -> startGl(listOf(show(i.getStringExtra("shader") ?: "medium", w, h, path, nearest, false)), secs * 1000L, overlay)
            "endurance" -> startGl(listOf(show("heavy", w, h, path, nearest, true)), 30_000L, false)
            "video" -> startVideo(i.getStringExtra("file") ?: "/sdcard/MediaPlayer/hwtest/v1080p30.mp4", overlay)
            "wifiopen" -> runWifiOpen()
            "wifiadd" -> runWifiAdd()
            "alias" -> runAlias(i.getStringExtra("state") == "on")
            else -> { mode = "keys"; runKeys() }
        }
    }

    // ------------------------------------------------------------------ GL modes

    private fun show(shader: String, w: Int, h: Int, path: Char, nearest: Boolean, finish: Boolean) =
        Step("$tag-$shader", shader, w, h, path, nearest, Int.MAX_VALUE, Long.MAX_VALUE, finish)

    private fun benchSteps(i: Intent): List<Step> {
        val shaders = (i.getStringExtra("shaders") ?: "trivial,medium,heavy").split(',')
        val res = (i.getStringExtra("res") ?: "960x540,640x360,480x270,320x180").split(',').map {
            val p = it.split('x'); p[0].toInt() to p[1].toInt()
        }
        val l = ArrayList<Step>()
        l += Step("clear-1080p", "trivial", 1920, 1080, 'C')
        l += Step("copy-1080p-from-320x180-nearest", "medium", 320, 180, 'R', true)
        l += Step("copy-1080p-from-960x540-linear", "medium", 960, 540, 'R', false)
        for (s in shaders) for ((w, h) in res) for (p in listOf('A', 'B'))
            l += Step("$s-${w}x$h-$p", s, w, h, p, true)
        return l
    }

    private fun startGl(steps: List<Step>, windowMs: Long, overlay: Boolean) {
        val (fw, fh) = display()
        val v = GLSurfaceView(this)
        v.setEGLContextClientVersion(2)
        v.setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        v.setRenderer(GlRunner(v, steps, fw, fh, this, windowMs))
        v.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        root.addView(v, FrameLayout.LayoutParams(-1, -1))
        glView = v
        if (overlay) addOverlay()
    }

    override fun onStepDone(step: Step, result: JSONObject) {
        Log.i(Out.TAG, "done ${step.name}")
    }

    override fun onAllDone(results: JSONArray) {
        val (fw, fh) = display()
        Out.json("bench", JSONObject().put("wall", Out.now()).put("display", "${fw}x$fh").put("steps", results))
        addLabel("BENCH DONE")
    }

    override fun onWindow(step: Step, stats: JSONObject) {
        windows.put(stats)
        when (mode) {
            "overlay" -> if (windows.length() == 1) Out.json("overlay-$tag", JSONObject()
                .put("wall", Out.now()).put("shader", step.shader).put("w", step.w).put("h", step.h)
                .put("path", step.path.toString()).put("window", stats))
            "endurance" -> {
                Out.append(File(Out.dir, "endurance.csv"), "${Out.now()},${stats.optDouble("t_s")},${stats.optDouble("fps")},${stats.optDouble("gpu_ms_mean")},${stats.optDouble("max_interval_ms")}")
                if (SystemClock.elapsedRealtime() - started >= secs * 1000L)
                    Out.json("endurance", JSONObject().put("wall", Out.now()).put("w", step.w).put("h", step.h)
                        .put("path", step.path.toString()).put("windows", windows))
            }
        }
    }

    // ------------------------------------------------------------------ overlay (test 6, 7)

    private fun logoPng(): Bitmap {
        // Drawn in code, encoded to PNG and decoded back: same path as a PNG file, no asset in git.
        val b = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xCCFF3080.toInt(); c.drawCircle(160f, 160f, 150f, p)
        p.color = 0xFFFFFFFF.toInt(); p.textSize = 90f; p.typeface = Typeface.DEFAULT_BOLD; p.textAlign = Paint.Align.CENTER
        c.drawText("MP", 160f, 190f, p)
        val bos = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val bytes = bos.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun addOverlay() {
        val img = ImageView(this).apply { setImageBitmap(logoPng()) }
        root.addView(img, FrameLayout.LayoutParams(320, 320, Gravity.TOP or Gravity.END).apply { setMargins(0, 80, 120, 0) })
        val tv = TextView(this).apply {
            textSize = 36f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
        }
        root.addView(tv, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(120, 0, 0, 80) })
        val tick = object : Runnable {
            override fun run() { tv.text = "MEDIAPLAYER overlay test   ${Out.now().substring(11, 19)}"; main.postDelayed(this, 1000) }
        }
        tick.run()
    }

    private fun addLabel(text: String) {
        val tv = TextView(this).apply { this.text = text; textSize = 28f; setTextColor(Color.YELLOW); setBackgroundColor(0x99000000.toInt()); setPadding(16, 8, 16, 8) }
        root.addView(tv, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(40, 40, 0, 0) })
    }

    private fun addBandLabels() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (t in listOf("1: fract(sin(dot(p, vec2(12.9898,78.233))) * 43758.5453), p = 4x4 block index",
                "2: same hash, p * 0.01 (small inputs)", "3: fract(sin(dot(mod(p,64), vec2(0.1271,0.3117))) * 41.37)")) {
            col.addView(TextView(this).apply {
                text = t; textSize = 22f; setTextColor(Color.YELLOW); setBackgroundColor(0xAA000000.toInt()); setPadding(12, 6, 12, 6)
            }, LinearLayout.LayoutParams(-2, 0, 1f))
        }
        root.addView(col, FrameLayout.LayoutParams(-2, -1).apply { setMargins(30, 20, 0, 0) })
    }

    // ------------------------------------------------------------------ video (test 7)

    private fun startVideo(file: String, overlay: Boolean) {
        val view = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
        }
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        val p = ExoPlayer.Builder(this).build()
        view.player = p
        val info = JSONObject().put("file", file)
        var dropped = 0
        var transitions = 0
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, n: Int, elapsedMs: Long) { dropped += n }
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initMs: Long, durMs: Long) { info.put("video_decoder", name) }
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initMs: Long, durMs: Long) { info.put("audio_decoder", name) }
            override fun onMediaItemTransition(t: AnalyticsListener.EventTime, item: MediaItem?, reason: Int) { transitions++ }
            override fun onPlayerError(t: AnalyticsListener.EventTime, e: androidx.media3.common.PlaybackException) { info.put("error", e.toString()) }
        })
        val item = MediaItem.fromUri(Uri.fromFile(File(file)))
        p.setMediaItems(listOf(item, item)) // same trick as v1: two items + REPEAT_ALL
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.volume = 1f
        p.prepare(); p.playWhenReady = true
        player = p
        if (overlay) addOverlay()
        main.postDelayed({
            val c = p.videoDecoderCounters
            c?.ensureUpdated()
            val j = JSONObject(info.toString()).put("wall", Out.now()).put("secs", secs).put("overlay", overlay)
                .put("dropped_reported", dropped).put("item_transitions", transitions)
                .put("video_format", p.videoFormat?.toString() ?: JSONObject.NULL)
                .put("audio_format", p.audioFormat?.toString() ?: JSONObject.NULL)
                .put("is_playing", p.isPlaying)
            if (c != null) j.put("rendered_output_buffers", c.renderedOutputBufferCount)
                .put("dropped_buffers", c.droppedBufferCount).put("skipped_output_buffers", c.skippedOutputBufferCount)
                .put("max_consecutive_dropped", c.maxConsecutiveDroppedBufferCount)
                .put("rendered_fps", c.renderedOutputBufferCount / secs.toDouble())
            Out.json("video-$tag", j)
        }, secs * 1000L)
    }

    private fun runOffscreenBench(i: Intent) {
        addLabel("offscreen GPU bench running")
        val shaders = (i.getStringExtra("shaders") ?: "trivial,medium,heavy").split(',')
        val res = (i.getStringExtra("res") ?: "960x540,640x360,480x270,320x180").split(',').map {
            val p = it.split('x'); p[0].toInt() to p[1].toInt()
        }
        Thread {
            val j = try { OffscreenBench.run(shaders, res) } catch (e: Exception) { JSONObject().put("error", e.toString()) }
            Out.json("bench-offscreen", j)
            main.post { addLabel("OFFSCREEN BENCH DONE") }
        }.start()
    }

    // ------------------------------------------------------------------ test 4 + 9

    private fun runInfo() {
        addLabel("info: GL + storage")
        Thread {
            val gl = try { GlInfo.run() } catch (e: Exception) { JSONObject().put("error", e.toString()) }
            Out.json("glinfo", gl)
            Out.json("storage", storageTest())
            main.post { addLabel("INFO DONE") }
        }.start()
    }

    private fun storageTest(): JSONObject {
        val j = JSONObject().put("wall", Out.now())
        j.put("perm_read", checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        j.put("perm_write", checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED)
        try {
            Out.base.mkdirs()
            val f = File(Out.base, "write-test.bin")
            val buf = ByteArray(1 shl 20) { (it and 0xff).toByte() }
            val t0 = SystemClock.elapsedRealtimeNanos()
            FileOutputStream(f).use { o -> repeat(16) { o.write(buf) }; o.fd.sync() }
            val t1 = SystemClock.elapsedRealtimeNanos()
            val size = f.length()
            val back = f.readBytes()
            val t2 = SystemClock.elapsedRealtimeNanos()
            j.put("write_16MB_ms", (t1 - t0) / 1e6).put("read_16MB_ms", (t2 - t1) / 1e6)
                .put("size_ok", size == 16L shl 20 && back.size.toLong() == size)
            j.put("deleted", f.delete())
            j.put("dir_writable", Out.base.canWrite()).put("ok", true)
        } catch (e: Exception) {
            j.put("ok", false).put("error", e.toString())
        }
        return j
    }

    // ------------------------------------------------------------------ test 10

    private fun wifiEvent(e: String) {
        wifiEvents.put(JSONObject().put("t_ms", SystemClock.elapsedRealtime() - started).put("event", e))
        Out.json("wifi-open", JSONObject().put("events", wifiEvents))
    }

    private fun runWifiOpen() {
        addLabel("wifi test: opening Android Wi-Fi settings")
        wifiEvent("create")
        main.postDelayed({
            try {
                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                wifiEvent("settings_started")
            } catch (e: Exception) {
                wifiEvent("settings_error: $e")
            }
        }, 1500)
    }

    @Suppress("DEPRECATION")
    private fun runWifiAdd() {
        addLabel("wifi test: addNetwork / removeNetwork")
        Thread {
            val j = JSONObject().put("wall", Out.now())
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                j.put("connected_before", wm.connectionInfo?.ssid)
                val conf = WifiConfiguration().apply {
                    SSID = "\"HWTEST-FAKE\""; preSharedKey = "\"hwtest-not-a-real-key\""
                    allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                }
                val id = wm.addNetwork(conf) // added only: never enableNetwork, the current link stays up
                j.put("add_network_id", id)
                j.put("listed_after_add", wm.configuredNetworks?.any { it.networkId == id && it.SSID == "\"HWTEST-FAKE\"" })
                if (id >= 0) j.put("remove_ok", wm.removeNetwork(id))
                j.put("listed_after_remove", wm.configuredNetworks?.any { it.SSID == "\"HWTEST-FAKE\"" })
                SystemClock.sleep(2000)
                j.put("connected_after", wm.connectionInfo?.ssid)
            } catch (e: Exception) {
                j.put("error", e.toString())
            }
            Out.json("wifi-add", j)
            main.post { addLabel("WIFI ADD DONE") }
        }.start()
    }

    // ------------------------------------------------------------------ test 8 helper

    private fun runAlias(on: Boolean) {
        packageManager.setComponentEnabledSetting(ComponentName(this, BootActivity::class.java),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        Out.json("alias", JSONObject().put("wall", Out.now()).put("boot_activity_enabled", on))
        finish()
    }

    // ------------------------------------------------------------------ test 3: remote keys

    private fun runKeys() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(80, 60, 80, 60); setBackgroundColor(0xFF101828.toInt()) }
        col.addView(TextView(this).apply {
            text = "Press 0 1 2 3 4 5 6 7 8 9, arrows, OK, Back, Menu"
            textSize = 46f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = "Each key is written to /sdcard/MediaPlayer/keys.log. Please do not press Home (it leaves this page)."
            textSize = 22f; setTextColor(0xFFAABBCC.toInt()); setPadding(0, 10, 0, 30)
        })
        val kv = TextView(this).apply { textSize = 30f; setTextColor(0xFF80FF80.toInt()); typeface = Typeface.MONOSPACE }
        col.addView(kv)
        keysView = kv
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        Out.append(keysLog, "# ${Out.now()} keys page started")
        logKeyLine("(waiting for keys)", false)
    }

    /** Full line in keys.log, short line on screen (`shown`). */
    private fun logKeyLine(s: String, toFile: Boolean = true, shown: String = s) {
        if (toFile) Out.append(keysLog, "${Out.now()} $s")
        keyLines.addFirst(shown)
        while (keyLines.size > 12) keyLines.removeLast()
        keysView?.text = keyLines.joinToString("\n")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (mode != "keys") return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            val dev = event.device
            logKeyLine("DOWN ${KeyEvent.keyCodeToString(event.keyCode)} code=${event.keyCode} scan=${event.scanCode} " +
                "repeat=${event.repeatCount} source=0x${Integer.toHexString(event.source)} device=\"${dev?.name ?: "?"}\"",
                shown = "${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")}   scan=${event.scanCode}   ${dev?.name ?: "?"}")
        }
        return true // everything consumed: Back and Menu never leave the page
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (mode != "keys") return super.dispatchGenericMotionEvent(ev)
        val now = SystemClock.elapsedRealtime()
        if (now - lastMouseLog > 500) {
            lastMouseLog = now
            val src = if (ev.isFromSource(InputDevice.SOURCE_MOUSE)) "MOUSE" else "MOTION"
            logKeyLine("$src ${MotionEvent.actionToString(ev.action)} x=${ev.x.toInt()} y=${ev.y.toInt()} device=\"${ev.device?.name ?: "?"}\"")
        }
        return true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (mode == "keys") logKeyLine("LEAVE (Home or another app took the screen)")
    }

    override fun onBackPressed() {
        if (mode == "keys") return
        super.onBackPressed()
    }
}
