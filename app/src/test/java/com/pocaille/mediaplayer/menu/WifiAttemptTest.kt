package com.pocaille.mediaplayer.menu

import org.junit.Assert.*
import org.junit.Test

class WifiAttemptTest {
    @Test fun existingOtherConnectionIsNotACompletedAttempt() {
        val a = WifiAttempt(42, "Target", 100)
        assertEquals(WifiAttempt.Result.PENDING, a.result(1, "Current", true, false, 2_000))
        assertEquals(WifiAttempt.Result.PENDING, a.result(42, "Target", false, false, 2_000))
        assertEquals(WifiAttempt.Result.CONNECTED, a.result(42, "Target", true, false, 2_000))
    }
    @Test fun authenticationFailureIsExplicit() {
        assertEquals(WifiAttempt.Result.WRONG_PASSWORD, WifiAttempt(42, "Target", 100).result(null, null, false, true, 200))
    }
    @Test fun timeoutUsesTheMonotonicDeadline() {
        val a = WifiAttempt(42, "Target", 100)
        assertEquals(WifiAttempt.Result.PENDING, a.result(null, null, false, false, 20_099))
        assertEquals(WifiAttempt.Result.TIMEOUT, a.result(null, null, false, false, 20_100))
    }
    @Test fun unsupportedSecurityNeverLooksLikeAnOpenNetwork() {
        assertFalse(WifiNetwork("Enterprise", "unsupported").supported)
        assertTrue(WifiNetwork("Open", "open").supported)
        assertTrue(WifiNetwork("Home", "WPA2").supported)
    }
}
