package com.pocaille.mediaplayer.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaylistTest {
    private val abcd = listOf("a.frag", "b.frag", "c.frag", "d.frag")

    @Test fun orderIsFollowedAndWraps() {
        val p = Playlist(abcd, shuffle = false)
        assertEquals(abcd + abcd, List(8) { p.next() })
    }

    @Test fun previousGoesBackInOrder() {
        val p = Playlist(abcd, shuffle = false)
        p.next(); p.next(); p.next()                      // c
        assertEquals("b.frag", p.previous())
        assertEquals("a.frag", p.previous())
        assertEquals("d.frag", p.previous())               // wraps backwards
        assertEquals("a.frag", p.next())
    }

    @Test fun failedItemIsSkippedAfterOneTry() {
        val p = Playlist(abcd, shuffle = false)
        assertEquals("a.frag", p.next())
        assertEquals("b.frag", p.next())
        p.markFailed("b.frag")                             // b did not compile
        assertEquals(listOf("c.frag", "d.frag", "a.frag", "c.frag", "d.frag"), List(5) { p.next() })
        assertEquals("c.frag", p.previous())
        assertEquals("a.frag", p.previous())               // previous skips it too
        p.clearFailed()                                    // reload: one more try
        assertEquals("b.frag", p.next())
    }

    @Test fun allFailedGivesNull() {
        val p = Playlist(listOf("a.frag", "b.frag"), shuffle = true, random = Random(1))
        p.markFailed("a.frag"); p.markFailed("b.frag")
        assertNull(p.next()); assertNull(p.previous())
        assertNull(Playlist(emptyList(), shuffle = false).next())
    }

    @Test fun shuffleNeverRepeatsImmediatelyAndPlaysEveryItemPerRound() {
        for (seed in 0 until 200) {
            val p = Playlist(abcd, shuffle = true, random = Random(seed))
            val seen = List(40) { p.next()!! }
            for (k in 1 until seen.size) assertNotEquals("seed $seed at $k: $seen", seen[k - 1], seen[k])
            for (round in seen.chunked(4)) assertEquals("seed $seed: $round", abcd.toSet(), round.toSet())
        }
    }

    @Test fun shuffleIsNotTheListOrder() {
        val orders = (0 until 50).map { seed -> Playlist(abcd, true, Random(seed)).let { p -> List(4) { p.next() } } }.toSet()
        assertTrue("only ${orders.size} different orders", orders.size > 5)
    }

    @Test fun shuffleSkipsFailedItemAndStillNoRepeat() {
        for (seed in 0 until 100) {
            val p = Playlist(abcd, shuffle = true, random = Random(seed))
            p.next()
            p.markFailed("c.frag")
            val seen = List(30) { p.next()!! }
            assertTrue("seed $seed: $seen", "c.frag" !in seen)
            for (k in 1 until seen.size) assertNotEquals(seen[k - 1], seen[k])
        }
    }

    @Test fun shufflePreviousWalksTheHistory() {
        val p = Playlist(abcd, shuffle = true, random = Random(7))
        val first = p.next(); val second = p.next(); p.next()
        assertEquals(second, p.previous())
        assertEquals(first, p.previous())
    }

    @Test fun singleItemRepeatsItself() {
        val p = Playlist(listOf("a.frag"), shuffle = true, random = Random(3))
        assertEquals(listOf("a.frag", "a.frag", "a.frag"), List(3) { p.next() })
    }
}
