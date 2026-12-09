package com.pocaille.mediaplayer.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VideoFrameCounterTest {
    private val p = 33_333L   // 30 fps, µs

    /** frames of a 30 fps file of `n` frames, looped `loops` times, released every 33.3 ms (+ extra gaps). */
    private fun play(c: VideoFrameCounter, n: Int, loops: Int, extraAt: Map<Int, Int> = emptyMap()): List<VideoFrameCounter.Event> {
        val seams = mutableListOf<VideoFrameCounter.Event>()
        var t = 1_000_000_000L; var k = 0
        repeat(loops) { repeat(n) { i ->
            t += p * 1000 * (1 + (extraAt[k] ?: 0))
            c.onFrame(i * p, t)?.let(seams::add)
            k++
        } }
        return seams
    }

    @Test fun seamlessLoopLosesNothing() {
        val c = VideoFrameCounter()
        val seams = play(c, 600, 3)
        val s = c.snapshot
        assertEquals(1800L, s.frames)
        assertEquals(0L, s.lost)
        assertEquals(2, s.seams)
        assertEquals(0L, s.seamLost)
        assertEquals(listOf(0L, 0L), seams.map { it.lost })
        assertEquals(30.0, s.fps!!, 0.01)
        assertEquals(33.333, s.periodMs!!, 0.01)
    }

    @Test fun lostFramesAtTheSeamAreCounted() {
        val c = VideoFrameCounter()
        val events = play(c, 600, 2, extraAt = mapOf(600 to 2, 100 to 1))
        val s = c.snapshot
        assertEquals(3L, s.lost)
        assertEquals(2L, s.seamLost)
        assertEquals(listOf(false to 1L, true to 2L), events.map { it.seam to it.lost })
        assertEquals(100.0, events[1].gapMs, 0.01)
    }

    @Test fun firstFrameAndJitterAreNotLosses() {
        val c = VideoFrameCounter()
        assertNull(c.onFrame(0, 5_000_000_000L))
        assertEquals(0L, c.snapshot.lost)
        assertNull(c.snapshot.fps)
        // 24 fps on 60 Hz: 33/50 ms cadence, no loss
        var t = 5_000_000_000L
        for (i in 1..48) { t += if (i % 2 == 0) 50_000_000L else 33_333_333L; c.onFrame(i * 41_667L, t) }
        assertEquals(0L, c.snapshot.lost)
        assertNotNull(c.snapshot.fps)
        c.reset()
        assertEquals(0L, c.snapshot.frames)
        assertNull(c.onFrame(0, 9_000_000_000L))
        assertEquals(0L, c.snapshot.lost)
    }
}
