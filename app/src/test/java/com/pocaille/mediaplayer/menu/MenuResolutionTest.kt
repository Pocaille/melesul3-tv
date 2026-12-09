package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.render.AdaptiveResolution.Level
import com.pocaille.mediaplayer.render.FrameStats
import com.pocaille.mediaplayer.render.ResolutionStep.*
import org.junit.Assert.*
import org.junit.Test

class MenuResolutionTest {
    @Test fun constrainedShaderGetsExactlyOneTemporaryResolutionRung() {
        val normal = Level(S640, false)
        assertEquals(Level(S480, false), MenuResolution.level(normal, null, S320))
        assertEquals(Level(S640, false), normal)
    }
    @Test fun provenLightShaderKeepsItsStep() {
        val normal = Level(S960, false)
        assertEquals(normal, MenuResolution.level(normal, FrameStats.Window(60, 16.67, 18.0, 0, 1.0), S320))
    }
    @Test fun missesReserveARungEvenAtTheTop() {
        assertEquals(Level(S640, false), MenuResolution.level(Level(S960, false), FrameStats.Window(60, 18.0, 24.0, 5, 1.08), S320))
    }
    @Test fun floorAndHalfRateAreRespected() {
        assertEquals(Level(S320, true), MenuResolution.level(Level(S320, true), null, S320))
        assertEquals(Level(S640, false), MenuResolution.level(Level(S640, false), null, S640))
    }
}
