package com.pocaille.mediaplayer.overlay

import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.Settings
import org.junit.Assert.*
import org.junit.Test

class OverlayPositionTest {
    private val zero = Settings.Pct2()
    private val margin = Settings.Pct2(5f, 10f)

    @Test fun allNineAnchorsUseTheSafeRectangle() {
        val xs = listOf(96f, 860f, 1624f)
        val ys = listOf(108f, 490f, 872f)
        Defaults.ANCHORS.forEachIndexed { i, anchor ->
            val b = OverlayPosition.place(1920, 1080, 200f, 100f, anchor, zero, margin)
            assertEquals(anchor, xs[i % 3], b.left, 0.001f)
            assertEquals(anchor, ys[i / 3], b.top, 0.001f)
            assertEquals(200f, b.width, 0f)
            assertEquals(100f, b.height, 0f)
        }
    }

    @Test fun offsetsArePercentagesOfTheFullOutput() {
        val b = OverlayPosition.place(1920, 1080, 200f, 100f, "center", Settings.Pct2(10f, -5f), margin)
        assertEquals(1052f, b.left, 0.001f)
        assertEquals(436f, b.top, 0.001f)
    }

    @Test fun outwardOffsetsNeverBreachTheSafeMargins() {
        Defaults.ANCHORS.forEach { anchor ->
            for (x in listOf(-50f, 50f)) for (y in listOf(-50f, 50f)) {
                val b = OverlayPosition.place(1920, 1080, 200f, 100f, anchor, Settings.Pct2(x, y), margin)
                assertTrue(b.left >= 96f && b.top >= 108f)
                assertTrue(b.right <= 1824f && b.bottom <= 972f)
            }
        }
    }

    @Test fun zeroMarginsPermitTheEdges() {
        val b = OverlayPosition.place(1920, 1080, 200f, 100f, "bottom-right", zero, zero)
        assertEquals(1920f, b.right, 0f)
        assertEquals(1080f, b.bottom, 0f)
    }

    @Test fun oversizedContentIsClippedToTheSafeAreaWithoutScalingText() {
        val b = OverlayPosition.place(1920, 1080, 9000f, 9000f, "center", zero, margin)
        assertEquals(OverlayPosition.safe(1920, 1080, margin), b)
    }

    @Test fun imageFitsAspectRatioThenScalesInsideSafeArea() {
        val (w, h) = OverlayPosition.imageSize(1920, 1080, 4000, 2000, 50f, margin)
        assertEquals(864f, w, 0.001f)
        assertEquals(432f, h, 0.001f)
        val (pw, ph) = OverlayPosition.imageSize(1920, 1080, 100, 400, 100f, margin)
        assertEquals(216f, pw, 0.001f)
        assertEquals(864f, ph, 0.001f)
    }

    @Test fun emptyOrInvalidImageHasNoSize() {
        assertEquals(0f to 0f, OverlayPosition.imageSize(1920, 1080, 0, 100, 50f, zero))
        assertEquals(0f to 0f, OverlayPosition.imageSize(1920, 1080, 100, -1, 50f, zero))
    }

    @Test fun geometryUsesTheOutputResolutionIncludingCrt() {
        val b = OverlayPosition.place(720, 576, 100f, 50f, "bottom-right", zero, Settings.Pct2(5f, 5f))
        assertEquals(684f, b.right, 0.001f)
        assertEquals(547.2f, b.bottom, 0.001f)
    }
}
