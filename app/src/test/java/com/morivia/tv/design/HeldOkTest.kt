package com.morivia.tv.design

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldOkTest {
    private val opened = 10_000L

    @Test
    fun theHeldKeysOwnEventsPickNothing() {
        // Repeats of the press that opened the menu.
        assertFalse(isFreshPress(down = true, repeatCount = 3, downTime = 9_200L, openedAt = opened))
        // A remote that sends the long press as a new first down, still of the old press.
        assertFalse(isFreshPress(down = true, repeatCount = 0, downTime = 9_200L, openedAt = opened))
        // Its release.
        assertFalse(isFreshPress(down = false, repeatCount = 0, downTime = 9_200L, openedAt = opened))
    }

    @Test
    fun aNewPressAfterOpeningWorks() {
        assertTrue(isFreshPress(down = true, repeatCount = 0, downTime = 10_400L, openedAt = opened))
    }

    @Test
    fun aNewPressHeldDownDoesNotPickTwice() {
        assertFalse(isFreshPress(down = true, repeatCount = 1, downTime = 10_400L, openedAt = opened))
    }
}
