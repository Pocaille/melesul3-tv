package com.pocaille.mediaplayer.server

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Random

class FastPngTest {
    private fun roundTrip(w: Int, h: Int, pixels: IntArray) {
        val png = FastPng.encode(w, h) { y, rows, into -> System.arraycopy(pixels, y * w, into, 0, rows * w) }
        // javax.imageio is in the JDK that runs the tests, not in android.jar: reached by reflection.
        val image = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java).invoke(null, ByteArrayInputStream(png))
        assertNotNull("a standard decoder reads it", image)
        val c = Class.forName("java.awt.image.BufferedImage")
        val int = Int::class.javaPrimitiveType
        assertEquals(w, c.getMethod("getWidth").invoke(image)); assertEquals(h, c.getMethod("getHeight").invoke(image))
        val rgb = c.getMethod("getRGB", int, int)
        for (y in 0 until h) for (x in 0 until w)
            assertEquals("pixel $x,$y", pixels[y * w + x] or (255 shl 24), rgb.invoke(image, x, y))
    }

    @Test fun noiseSurvivesTheSubFilterAndTheBands() {
        val w = 37; val h = FastPng.BAND * 2 + 5   // more than two bands, last one partial
        val random = Random(0000)
        roundTrip(w, h, IntArray(w * h) { random.nextInt() })
    }

    @Test fun flatAreasAndOnePixelImages() {
        roundTrip(64, 3, IntArray(64 * 3) { if (it % 64 < 32) 0xFF1122BE.toInt() else 0xFFF2F2F2.toInt() })
        roundTrip(1, 1, intArrayOf(0x00FF8000))
    }

    @Test fun flatScreenStaysSmall() {
        val w = 1920; val h = 1080
        val png = FastPng.encode(w, h) { _, rows, into -> java.util.Arrays.fill(into, 0, rows * w, 0xFF000000.toInt()) }
        assertTrue("black 1080p in ${png.size} bytes", png.size < 100_000)
    }
}
