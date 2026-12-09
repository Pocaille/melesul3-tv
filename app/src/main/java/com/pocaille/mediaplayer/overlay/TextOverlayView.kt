package com.pocaille.mediaplayer.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import com.pocaille.mediaplayer.core.Log
import com.pocaille.mediaplayer.settings.Settings
import kotlin.math.ceil

/** Native output pixels, never the GL surface's reduced dimensions. StaticLayout does Unicode-aware
 * wrapping once per change. onDraw only replays that layout: no allocation, I/O, timer or animation. */
class TextOverlayView(ctx: Context) : View(ctx) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private var cfg = Settings.Text()
    private var margin = Settings.Pct2(5f, 5f)
    private var phrase = ""
    private var layout: StaticLayout? = null
    private var box = OverlayPosition.Box(0f, 0f, 0f, 0f)
    private var stroke = 0f
    private var fillColor = Color.WHITE
    private var outlineColor = Color.BLACK
    private var pendingDraw = false
    private var requestedAt = 0L
    private var drawnAt = 0L
    var drawCount = 0L
        private set
    private var hardware = false
    // The diagnostic runs after draw, not inside it. It measures submission to the window canvas;
    // SurfaceFlinger --latency in check-t4.sh measures presentation separately.
    private val reportDraw = object : Runnable {
        override fun run() {
            if (pendingDraw) return // Hidden/paused: the next actual change schedules a new report.
            Log.i("Overlay", "text drawn: viewport=${width}x$height block=${box.left},${box.top},${box.width},${box.height} " +
                "anchor=${cfg.anchor} sizePct=${cfg.sizePct} opacity=${cfg.opacity} nativePx=${paint.textSize} " +
                "lines=${layout?.lineCount ?: 0} uptimeMs=$drawnAt latencyMs=${drawnAt - requestedAt} hardware=$hardware draws=$drawCount phrase=$phrase")
        }
    }

    init { visibility = GONE }

    fun apply(config: Settings.Text, safeMargin: Settings.Pct2 = margin, changedAt: Long = SystemClock.uptimeMillis()) {
        if (config == cfg && safeMargin == margin) return
        cfg = config; margin = safeMargin
        visibility = if (cfg.enabled) VISIBLE else GONE
        // Opacity applies to the complete glyph + outline group, including overlapping pixels.
        // No alpha animation or continuous redraw.
        alpha = cfg.opacity
        rebuild(changedAt)
    }

    fun setFont(font: Typeface, changedAt: Long = SystemClock.uptimeMillis()) {
        if (paint.typeface === font) return
        paint.typeface = font
        rebuild(changedAt)
    }

    fun showPhrase(s: String, changedAt: Long = SystemClock.uptimeMillis()) {
        if (phrase == s) return
        phrase = s
        rebuild(changedAt)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { rebuild(SystemClock.uptimeMillis()) }

    @Suppress("DEPRECATION") // API 21 has this constructor; no dependency needed.
    private fun rebuild(changedAt: Long) {
        requestedAt = changedAt
        if (width <= 0 || height <= 0) return
        paint.textSize = height * cfg.sizePct / 100f
        stroke = if (cfg.outline) (paint.textSize / 28f).coerceAtLeast(1f) else 0f
        paint.strokeWidth = stroke
        val color = Color.parseColor(cfg.color)
        fillColor = color
        outlineColor = Color.alpha(color) shl 24
        paint.style = Paint.Style.FILL
        val area = OverlayPosition.safe(width, height, margin)
        // Include stroke and a little glyph overhang inside the safe area, without scaling the font.
        val inset = ceil(stroke + paint.textSize * 0.08f).toInt()
        val maxWidth = (area.width.toInt() - 2 * inset).coerceAtLeast(1)
        val alignment = when {
            cfg.anchor.endsWith("left") -> Layout.Alignment.ALIGN_NORMAL
            cfg.anchor.endsWith("right") -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_CENTER
        }
        val measure = StaticLayout(phrase, paint, maxWidth, alignment, 1f, 0f, true)
        var tightWidth = 1f
        for (line in 0 until measure.lineCount) tightWidth = maxOf(tightWidth, measure.getLineWidth(line))
        val textWidth = ceil(tightWidth).toInt().coerceIn(1, maxWidth)
        layout = StaticLayout(phrase, paint, textWidth, alignment, 1f, 0f, true)
        box = OverlayPosition.place(width, height, textWidth + 2f * inset, layout!!.height + 2f * inset,
            cfg.anchor, cfg.offsetPct, margin)
        drawInset = inset.toFloat()
        pendingDraw = true
        invalidate()
        removeCallbacks(reportDraw)
        postDelayed(reportDraw, 80)
    }

    private var drawInset = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val text = layout ?: return
        canvas.save()
        canvas.clipRect(box.left, box.top, box.right, box.bottom)
        canvas.translate(box.left + drawInset, box.top + drawInset)
        if (stroke > 0f) {
            paint.style = Paint.Style.STROKE; paint.color = outlineColor
            text.draw(canvas)
        }
        paint.style = Paint.Style.FILL; paint.color = fillColor
        text.draw(canvas)
        canvas.restore()
        drawCount++
        if (pendingDraw) {
            pendingDraw = false
            drawnAt = SystemClock.uptimeMillis()
            hardware = canvas.isHardwareAccelerated
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(reportDraw)
        super.onDetachedFromWindow()
    }
}
