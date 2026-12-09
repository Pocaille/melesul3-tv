package com.pocaille.mediaplayer.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.Color
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import android.widget.TextView
import android.view.Gravity
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.core.Storage
import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import com.pocaille.mediaplayer.settings.SettingsStore
import java.io.File
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt


private const val QR_PX = 360   // 1080p screen: about a third of the height, readable from a couch
/** Layer 2 of PLAN.md 4.1. Full output size, above FadeView, below the future menu.
 * UI state only lives on the main thread; files, fonts and bitmap decoding only on io. Independent
 * generations reject stale loads, including an activity destroyed while a decode is still running. */
class OverlayLayer(ctx: Context, private val store: SettingsStore, private val storage: Storage,
                   private val io: Executor, private val safeMode: Boolean = false) : FrameLayout(ctx) {
    private val ui = Handler(Looper.getMainLooper())
    private val text = TextOverlayView(ctx)
    private val image = ImageOverlayView(ctx)
    private fun label(size: Float) = TextView(context).apply {
        setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE; textSize = size
    }
    private val identifyTitle = label(36f).apply { text = "MELESUL3.TV" }
    private val identifyQr = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    private val identifyAddress = label(30f)
    private val identifyHint = label(18f).apply { text = "OK: close"; alpha = 0.6f }
    /** Address screen (SHOW ADDRESS): stays until OK or BACK (MainActivity.dispatchKeyEvent). */
    private val identify = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        setBackgroundColor(0xEE000000.toInt()); visibility = GONE
        addView(identifyTitle)
        addView(identifyQr, LinearLayout.LayoutParams(QR_PX, QR_PX).apply { topMargin = 24; bottomMargin = 24; gravity = Gravity.CENTER_HORIZONTAL })
        addView(identifyAddress)
        addView(identifyHint, LinearLayout.LayoutParams(-2, -2).apply { topMargin = 24; gravity = Gravity.CENTER_HORIZONTAL })
    }
    val identifying get() = identify.visibility == VISIBLE
    private var current = store.current
    private var started = false
    private var resumed = false
    private var source: PhraseSource? = null
    private var sourceKey: SourceKey? = null
    private var fontKey: String? = null
    private var imageKey: ImageKey? = null
    private var bitmap: Bitmap? = null
    private var sourceGen = 0
    private var fontGen = 0
    private var imageGen = 0
    private val rotate = object : Runnable {
        override fun run() {
            if (!started || !resumed || !current.text.enabled) return
            source?.let { text.showPhrase(it.next()) }
            schedule()
        }
    }
    private val listener: (Settings, Settings) -> Unit = { _, _ ->
        // Use the latest snapshot even if updates from different callers arrived out of order.
        val changedAt = SystemClock.uptimeMillis()
        if (Looper.myLooper() == Looper.getMainLooper()) refresh(changedAt)
        else ui.post { refresh(changedAt) }
    }

    init {
        clipChildren = true
        isClickable = false; isFocusable = false
        addView(image, LayoutParams(1, 1))
        addView(text, LayoutParams(-1, -1))
        addView(identify, LayoutParams(-1, -1))
    }

    /** Transient diagnostic, including in safe mode. Never changes saved overlay settings. */
    fun identify(address: String) {
        identifyAddress.text = address
        identifyQr.setImageBitmap(if (address.startsWith("http")) qr(address) else null)
        identify.visibility = VISIBLE
    }

    fun hideIdentify() { identify.visibility = GONE }

    /** Black modules on a white square with a quiet zone, scaled without smoothing. */
    private fun qr(text: String): Bitmap? = try {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2))
        val b = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.ARGB_8888)
        for (y in 0 until m.height) for (x in 0 until m.width) b.setPixel(x, y, if (m.get(x, y)) Color.BLACK else Color.WHITE)
        Bitmap.createScaledBitmap(b, QR_PX, QR_PX, false)
    } catch (e: Exception) { Log.w("overlay", "QR failed: $e"); null }

    fun start() {
        if (started) return
        started = true
        store.addListener(listener)
        refresh(SystemClock.uptimeMillis())
    }

    fun stop() {
        started = false
        store.removeListener(listener)
        ui.removeCallbacksAndMessages(null)
        sourceGen++; fontGen++; imageGen++
        source = null; bitmap = null
        image.show(null)
    }

    fun onResume() { resumed = true; schedule() }
    fun onPause() { resumed = false; ui.removeCallbacks(rotate) }

    fun status() { Log.i("Overlay", "overlay status: textDraws=${text.drawCount} viewport=${width}x$height imageLoaded=${bitmap != null}") }

    /** Explicit API reload also reopens replaced lists, fonts and PNGs with an unchanged name. */
    fun reload() {
        sourceKey = null; fontKey = null; imageKey = null
        refresh(SystemClock.uptimeMillis())
    }

    private fun refresh(changedAt: Long) {
        if (!started) return
        val previous = current
        current = store.current.let { if (safeMode) it.copy(text = it.text.copy(enabled = false), image = it.image.copy(enabled = false)) else it }
        val cfg = current.text
        text.apply(cfg, current.output.safeMarginPct, changedAt)
        if (cfg.enabled) {
            val key = SourceKey(cfg.source, cfg.fixed, cfg.listFiles, cfg.shuffle)
            if (key != sourceKey) {
                sourceKey = key
                source = null
                text.showPhrase(cfg.fixed, changedAt)
                val g = ++sourceGen
                io.execute {
                    val loaded = PhraseSource.load(cfg, storage.textsDir, problem = ::problem)
                    ui.post {
                        if (!started || g != sourceGen) return@post
                        source = loaded
                        text.showPhrase(loaded.next(), changedAt)
                        schedule()
                    }
                }
            }
            if (cfg.font != fontKey) {
                fontKey = cfg.font
                val g = ++fontGen
                io.execute {
                    val loaded = loadFont(cfg.font)
                    ui.post { if (started && g == fontGen) text.setFont(loaded, changedAt) }
                }
            }
        }
        if (previous.text != cfg) schedule()
        requestImage()
        positionImage()
    }

    private fun schedule() {
        ui.removeCallbacks(rotate)
        if (started && resumed && current.text.enabled && source?.rotates == true)
            ui.postDelayed(rotate, current.text.intervalSec * 1000L)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (started) { requestImage(); positionImage() }
    }

    private fun requestImage() {
        if (!current.image.enabled) {
            imageGen++
            imageKey = null; bitmap = null; image.show(null); image.visibility = GONE
            return
        }
        if (width <= 0 || height <= 0) return
        val key = ImageKey(current.image.file, width, height)
        if (key == imageKey) return
        imageKey = key
        bitmap = null; image.show(null); image.visibility = GONE
        val g = ++imageGen
        io.execute {
            val loaded = loadImage(key)
            ui.post {
                if (!started || g != imageGen) return@post
                bitmap = loaded
                image.show(loaded)
                positionImage()
            }
        }
    }

    private fun positionImage() {
        val b = bitmap
        val cfg = current.image
        image.visibility = if (cfg.enabled && b != null) VISIBLE else GONE
        if (b == null || width <= 0 || height <= 0) return
        val margin = current.output.safeMarginPct
        val (w, h) = OverlayPosition.imageSize(width, height, b.width, b.height, cfg.scalePct, margin)
        val box = OverlayPosition.place(width, height, w, h, cfg.anchor, cfg.offsetPct, margin)
        val p = image.layoutParams as LayoutParams
        val iw = box.width.roundToInt().coerceAtLeast(1)
        val ih = box.height.roundToInt().coerceAtLeast(1)
        val x = box.left.roundToInt(); val y = box.top.roundToInt()
        if (p.width != iw || p.height != ih || p.leftMargin != x || p.topMargin != y) {
            p.width = iw; p.height = ih; p.leftMargin = x; p.topMargin = y
            image.layoutParams = p
        }
        image.alpha = cfg.opacity
        Log.i("Overlay", "image placed: viewport=${width}x$height bitmap=${b.width}x${b.height} " +
            "block=$x,$y,$iw,$ih anchor=${cfg.anchor} opacity=${cfg.opacity} alpha=${b.hasAlpha()}")
    }

    /** io thread. System aliases are resolved here too; external fonts are never opened by onDraw. */
    private fun loadFont(name: String): Typeface = try {
        if (name.startsWith("builtin:")) when (val id = name.removePrefix("builtin:")) {
            "pixel" -> Typeface.create("monospace", Typeface.BOLD)
            "mono", "monospace" -> Typeface.MONOSPACE
            "bold", "heavy", "grasse", "sans-serif-black" -> Typeface.create("sans-serif-black", Typeface.NORMAL)
            "default", "sans-serif" -> Typeface.DEFAULT
            "serif" -> Typeface.SERIF
            else -> { problem("font $id: unknown built-in; default font used"); Typeface.DEFAULT }
        } else {
            require(Defaults.isFileName(name) && (name.endsWith(".ttf", true) || name.endsWith(".otf", true))) { "not a font file name" }
            Typeface.createFromFile(File(storage.fontsDir, name))
        }
    } catch (e: Exception) {
        problem("font $name: ${e.message}; default font used")
        Typeface.DEFAULT
    }

    /** Decode once for a file/output pair. Scale/opacity/anchor/margin changes reuse this bitmap. */
    private fun loadImage(key: ImageKey): Bitmap? = try {
        require(Defaults.isFileName(key.file) && key.file.endsWith(".png", true)) { "not a PNG file name" }
        val f = File(storage.imagesDir, key.file)
        require(f.isFile && f.canRead()) { "missing or unreadable" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outMimeType == "image/png") { "invalid PNG" }
        val ratio = min(1.0, min(key.width.toDouble() / bounds.outWidth, key.height.toDouble() / bounds.outHeight))
        val targetW = max(1, (bounds.outWidth * ratio).roundToInt())
        val targetH = max(1, (bounds.outHeight * ratio).roundToInt())
        var sample = 1
        while (bounds.outWidth / (sample * 2L) >= targetW && bounds.outHeight / (sample * 2L) >= targetH) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false
        }
        val decoded = BitmapFactory.decodeFile(f.path, options) ?: error("PNG decoder returned no bitmap")
        val result = if (decoded.width == targetW && decoded.height == targetH) decoded else
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { decoded.recycle() }
        Log.i("Overlay", "image decoded: ${key.file} source=${bounds.outWidth}x${bounds.outHeight} bitmap=${result.width}x${result.height} alpha=${result.hasAlpha()}")
        result
    } catch (e: Exception) {
        problem("image ${key.file}: ${e.message}; no image")
        null
    } catch (e: OutOfMemoryError) {
        problem("image ${key.file}: insufficient bitmap memory; no image")
        null
    }

    /** Called only by loaders on io: persistent diagnostic without any UI-thread file I/O. */
    private fun problem(message: String) {
        Log.w("Overlay", message)
        try { File(storage.logsDir, "overlay.log").appendText("${SystemClock.elapsedRealtime()} $message\n") }
        catch (e: Exception) { Log.w("Overlay", "overlay journal not written", e) }
    }

    private data class SourceKey(val source: String, val fixed: String, val files: List<String>, val shuffle: Boolean)
    private data class ImageKey(val file: String, val width: Int, val height: Int)
}
