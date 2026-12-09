package com.pocaille.mediaplayer.server

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.nio.ByteBuffer

/** A fallback app composition, not a privileged system screenshot. Native overlay + actual current
 * background pixels (glReadPixels at the render step, or PixelCopy for a video surface). */
object ScreenCapture {
    data class Background(val width: Int, val height: Int, val rgba: ByteBuffer? = null, val bitmap: Bitmap? = null,
                          val destination: Rect? = null, val mode: String = "glReadPixels")
    data class Scene(val background: Background, val overlay: Bitmap)

    /** HTTP worker only: color conversion, vertical flip, upscaling, PNG compression (FastPng). */
    fun response(scene: Scene): Response {
        val bg = scene.background
        val bitmap = bg.bitmap ?: run {
            val bytes = bg.rgba ?: throw HttpError(503, "Background pixels unavailable")
            val pixels = IntArray(bg.width * bg.height)
            bytes.position(0)
            for (y in 0 until bg.height) for (x in 0 until bg.width) {
                val r = bytes.get().toInt() and 255; val g = bytes.get().toInt() and 255
                val b = bytes.get().toInt() and 255; val a = bytes.get().toInt() and 255
                pixels[(bg.height - y - 1) * bg.width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            Bitmap.createBitmap(pixels, bg.width, bg.height, Bitmap.Config.ARGB_8888)
        }
        val composed = Bitmap.createBitmap(scene.overlay.width, scene.overlay.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(composed)
            canvas.drawColor(android.graphics.Color.BLACK)
            canvas.drawBitmap(bitmap, null, bg.destination ?: Rect(0, 0, composed.width, composed.height), Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.drawBitmap(scene.overlay, 0f, 0f, null)
            val w = composed.width
            val png = FastPng.encode(w, composed.height) { y, rows, into -> composed.getPixels(into, 0, w, 0, y, w, rows) }
            return Response.bytes(200, "image/png", png, mapOf(
                "X-Capture-Mode" to "app-composite; background=${bg.mode}; overlay=native; system-ui=excluded",
                "X-Background-Size" to "${bg.width}x${bg.height}",
                "X-Capture-Note" to "Background scaled from render pixels; hardware scaler and system UI are not captured"))
        } finally { bitmap.recycle(); composed.recycle(); scene.overlay.recycle() }
    }
}
