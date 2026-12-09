package com.pocaille.mediaplayer.server

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * PNG writer of the API screenshot: 8-bit RGB, Sub filter, zlib at its fastest level, pixels read in bands.
 * Bitmap.compress (best compression, on an HTTP worker at background priority) took about 3 s for
 * 1920x1080 on the box; this one keeps the same pixels (lossless) in a somewhat larger file. No Android class.
 */
object FastPng {
    const val BAND = 64

    /** read(y, rows, into): `rows` rows of ARGB pixels starting at row y, written at the start of `into`. */
    fun encode(width: Int, height: Int, read: (y: Int, rows: Int, into: IntArray) -> Unit): ByteArray {
        require(width > 0 && height > 0) { "empty image" }
        val out = ByteArrayOutputStream(width * height / 2 + 1024)
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val header = ByteArray(13)
        int(header, 0, width); int(header, 4, height)
        header[8] = 8; header[9] = 2   // 8 bits per channel, RGB; deflate, standard filters, not interlaced
        chunk(out, "IHDR", header, header.size)

        val data = ByteArrayOutputStream(width * height / 2 + 1024)
        val deflater = Deflater(Deflater.BEST_SPEED)
        try {
            val pixels = IntArray(width * BAND)
            val stride = 1 + width * 3
            val raw = ByteArray(stride * BAND)
            val packed = ByteArray(64 * 1024)
            var y = 0
            while (y < height) {
                val rows = minOf(BAND, height - y)
                read(y, rows, pixels)
                var o = 0; var i = 0
                for (row in 0 until rows) {
                    raw[o++] = 1   // Sub: each byte minus the same channel of the pixel on its left
                    var pr = 0; var pg = 0; var pb = 0
                    for (x in 0 until width) {
                        val p = pixels[i++]
                        val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                        raw[o++] = (r - pr).toByte(); raw[o++] = (g - pg).toByte(); raw[o++] = (b - pb).toByte()
                        pr = r; pg = g; pb = b
                    }
                }
                deflater.setInput(raw, 0, o)
                while (!deflater.needsInput()) data.write(packed, 0, deflater.deflate(packed))
                y += rows
            }
            deflater.finish()
            while (!deflater.finished()) data.write(packed, 0, deflater.deflate(packed))
        } finally { deflater.end() }
        chunk(out, "IDAT", data.toByteArray(), data.size())
        chunk(out, "IEND", ByteArray(0), 0)
        return out.toByteArray()
    }

    private fun int(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte(); b[at + 1] = (v ushr 16).toByte(); b[at + 2] = (v ushr 8).toByte(); b[at + 3] = v.toByte()
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, payload: ByteArray, length: Int) {
        val n = ByteArray(4); int(n, 0, length); out.write(n)
        val tag = type.toByteArray(Charsets.ISO_8859_1)
        val crc = CRC32().apply { update(tag); update(payload, 0, length) }
        out.write(tag); out.write(payload, 0, length)
        int(n, 0, crc.value.toInt()); out.write(n)
    }
}
