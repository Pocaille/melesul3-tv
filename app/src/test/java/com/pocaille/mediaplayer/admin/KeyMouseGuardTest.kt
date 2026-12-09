package com.pocaille.mediaplayer.admin

import org.junit.Assert.*
import org.junit.Test

class KeyMouseGuardTest {
    private fun guard(start: String?): Pair<KeyMouseGuard, MutableList<String>> {
        val writes = mutableListOf<String>()
        var value = start
        return KeyMouseGuard({ name -> assertEquals(KeyMouseGuard.PROP, name); value }) { v -> writes += v; value = v } to writes
    }

    @Test fun onIsPutBackToOffOnce() {
        val (g, writes) = guard("on")
        assertTrue(g.check())
        assertFalse(g.check())
        assertEquals(listOf("off"), writes)
        assertEquals(1, g.resets)
    }
    @Test fun offOrUnknownWritesNothing() {
        for (v in listOf("off", "", null, "ON?")) {
            val (g, writes) = guard(v)
            assertFalse(g.check()); assertTrue(writes.isEmpty())
        }
    }
}
