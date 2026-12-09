package com.pocaille.mediaplayer.overlay

import com.pocaille.mediaplayer.settings.Settings
import kotlin.math.min

/** Pure pixel geometry shared by the views and JVM tests. Percent offsets refer to the full output.
 * Safety margins win over offsets: the complete block stays inside the safe rectangle. */
object OverlayPosition {
    data class Box(val left: Float, val top: Float, val width: Float, val height: Float) {
        val right get() = left + width
        val bottom get() = top + height
    }

    fun safe(width: Int, height: Int, margin: Settings.Pct2): Box {
        val x = width * margin.x.coerceIn(0f, 20f) / 100f
        val y = height * margin.y.coerceIn(0f, 20f) / 100f
        return Box(x, y, (width - 2 * x).coerceAtLeast(0f), (height - 2 * y).coerceAtLeast(0f))
    }

    fun place(width: Int, height: Int, blockWidth: Float, blockHeight: Float, anchor: String,
              offset: Settings.Pct2, margin: Settings.Pct2): Box {
        val area = safe(width, height, margin)
        val w = blockWidth.coerceIn(0f, area.width)
        val h = blockHeight.coerceIn(0f, area.height)
        val x = when { anchor.endsWith("left") -> 0f; anchor.endsWith("right") -> 1f; else -> 0.5f }
        val y = when { anchor.startsWith("top") -> 0f; anchor.startsWith("bottom") -> 1f; else -> 0.5f }
        return Box((area.left + (area.width - w) * x + width * offset.x / 100f).coerceIn(area.left, area.right - w),
            (area.top + (area.height - h) * y + height * offset.y / 100f).coerceIn(area.top, area.bottom - h), w, h)
    }

    /** Fit the aspect ratio in the safe rectangle, then scale by the requested percent. */
    fun imageSize(width: Int, height: Int, imageWidth: Int, imageHeight: Int, scalePct: Float,
                  margin: Settings.Pct2): Pair<Float, Float> {
        if (imageWidth <= 0 || imageHeight <= 0) return 0f to 0f
        val area = safe(width, height, margin)
        val factor = min(area.width / imageWidth, area.height / imageHeight) * scalePct.coerceIn(1f, 100f) / 100f
        return imageWidth * factor to imageHeight * factor
    }
}
