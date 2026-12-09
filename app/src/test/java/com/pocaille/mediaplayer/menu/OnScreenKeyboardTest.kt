package com.pocaille.mediaplayer.menu

import org.junit.Assert.*
import org.junit.Test

class OnScreenKeyboardTest {
    @Test fun arrowsAndOkTypeTheSelectedCharacter() {
        val k = OnScreenKeyboard(); k.key(MenuKey.RIGHT); k.key(MenuKey.OK)
        k.key(MenuKey.DOWN); k.key(MenuKey.OK); assertEquals("bl", k.text)
    }
    @Test fun uppercaseIsAvailableFromTheFirstCellWithUp() {
        val k = OnScreenKeyboard(); k.key(MenuKey.UP); k.key(MenuKey.OK)
        assertTrue(k.uppercase); k.key(MenuKey.DOWN); k.key(MenuKey.OK)
        assertEquals("A", k.text); assertEquals("A", k.labels()[0][0])
    }
    @Test fun deleteRemovesExactlyOneCharacterIncludingEmptyInput() {
        val k = OnScreenKeyboard(); k.digit(1); k.digit(2)
        k.key(MenuKey.UP); repeat(2) { k.key(MenuKey.RIGHT) }
        repeat(3) { k.key(MenuKey.OK) }; assertEquals("", k.text)
    }
    @Test fun directDigitsTypeRegardlessOfFocusOrCase() {
        val k = OnScreenKeyboard(); k.key(MenuKey.UP); k.key(MenuKey.OK)
        (0..9).forEach { k.digit(it) }; assertEquals("0123456789", k.text)
    }
    @Test fun everyPrintablePasswordCharacterIsReachable() {
        val k = OnScreenKeyboard()
        val lower = k.labels().dropLast(1).flatten().joinToString("")
        k.key(MenuKey.UP); k.key(MenuKey.OK)
        val upper = k.labels().dropLast(1).flatten().joinToString("")
        for (c in '!'.code..'~'.code) assertTrue("missing ${c.toChar()}", c.toChar() in lower + upper)
        k.key(MenuKey.RIGHT); k.key(MenuKey.OK); assertEquals(" ", k.text)
    }
    @Test fun shorterRowsClampFocusAndHorizontalMovementWraps() {
        val k = OnScreenKeyboard(); k.key(MenuKey.LEFT); assertEquals(9, k.column)
        k.key(MenuKey.UP); assertEquals(3, k.column)
        k.key(MenuKey.RIGHT); assertEquals(0, k.column)
        k.key(MenuKey.DOWN); assertEquals(0, k.row)
    }
    @Test fun submitAndSaveOnlyAreDistinctActions() {
        val k = OnScreenKeyboard(allowSaveOnly = true); k.key(MenuKey.UP)
        repeat(3) { k.key(MenuKey.RIGHT) }
        assertEquals(OnScreenKeyboard.Result.SUBMIT, k.key(MenuKey.OK))
        k.key(MenuKey.RIGHT); assertEquals(OnScreenKeyboard.Result.SAVE_ONLY, k.key(MenuKey.OK))
    }
    @Test fun lengthIsBoundedAndClearRemovesTheSecret() {
        val k = OnScreenKeyboard(maxLength = 8); repeat(20) { k.digit(7) }
        assertEquals("77777777", k.text); k.clear(); assertEquals("", k.text)
    }
}
