package com.pocaille.mediaplayer.menu

import com.pocaille.mediaplayer.settings.Defaults
import com.pocaille.mediaplayer.settings.SettingsJson
import org.junit.Assert.*
import org.junit.Test

class KeyComboDetectorTest {
    private fun type(d: KeyComboDetector, digits: String, start: Long = 0L) =
        digits.mapIndexed { i, c -> d.key(c.digitToInt(), start + 100L * i) }

    @Test fun correctCodeOpensOnlyOnLastDigit() {
        assertEquals(listOf(false, false, false, true), type(KeyComboDetector(), "0000"))
    }
    @Test fun wrongCodeDoesNothing() { assertFalse(type(KeyComboDetector(), "1138").any { it }) }
    @Test fun exactlyThreeSecondsOfInactivityResets() {
        val d = KeyComboDetector(); type(d, "113")
        assertFalse(d.key(7, 3_200))
        assertTrue(type(d, "0000", 3_300).last())
    }
    @Test fun anyKeyCountsAsActivityButDoesNotEnterADigit() {
        val d = KeyComboDetector(); type(d, "113")
        assertFalse(d.key(null, 2_900)); assertTrue(d.key(7, 5_800))
    }
    @Test fun changingCodeDiscardsOldPrefix() {
        val d = KeyComboDetector(); type(d, "113"); d.code = "2137"
        assertFalse(d.key(7, 400)); assertTrue(type(d, "2137", 500).last())
    }
    @Test fun sameCodeDoesNotDiscardPrefix() {
        val d = KeyComboDetector(); type(d, "113"); d.code = "0000"
        assertTrue(d.key(7, 400))
    }
    @Test fun extraDigitsBeforeCodeAreKeptAsASlidingSuffix() {
        assertEquals(1, type(KeyComboDetector(), "99010000").count { it })
    }
    @Test fun eightDigitsAndLeadingZeroAreSupportedBySettingsAndDetector() {
        val code = "01234567"
        assertTrue(type(KeyComboDetector(code), "999$code").last())
        assertEquals(code, SettingsJson.decode("""{"menuCode":"$code"}""").settings.menuCode)
        assertTrue(Defaults.isMenuCode("12345"))
        listOf("123", "123456789", "abcd", "１２３４").forEach { assertFalse(Defaults.isMenuCode(it)) }
    }
    @Test fun successfulCodeCannotReuseOldDigits() {
        val d = KeyComboDetector(); type(d, "0000"); assertFalse(d.key(7, 500))
    }
}
