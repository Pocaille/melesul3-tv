package com.pocaille.mediaplayer.overlay

import android.content.Context
import android.graphics.Bitmap
import android.widget.ImageView

/** Bitmap prepared on the I/O executor, drawn by the normal Android window above the background.
 * View alpha preserves per-pixel PNG alpha. Never recycle a bitmap still used by the render thread. */
class ImageOverlayView(ctx: Context) : ImageView(ctx) {
    init {
        scaleType = ScaleType.FIT_CENTER
        adjustViewBounds = false
        visibility = GONE
    }

    fun show(bitmap: Bitmap?) { setImageBitmap(bitmap) }
}
