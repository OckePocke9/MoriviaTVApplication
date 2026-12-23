package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionPressesTest {
    @Test
    fun fourPressesDoNothing() {
        val presses = VersionPresses()
        repeat(4) { assertFalse(presses.press()) }
    }

    @Test
    fun theFifthPressTurnsTheBuildNumberOnOrOff() {
        val presses = VersionPresses()
        repeat(4) { presses.press() }
        assertTrue(presses.press())
        // Five more for the way back.
        repeat(4) { assertFalse(presses.press()) }
        assertTrue(presses.press())
    }

    @Test
    fun theCountStartsAgainWhenFocusLeavesTheRow() {
        val presses = VersionPresses()
        repeat(4) { presses.press() }
        presses.reset()
        repeat(4) { assertFalse(presses.press()) }
        assertTrue(presses.press())
    }

    @Test
    fun aViewerSeesOnlyTheVersion() {
        assertEquals("0.1", VersionPresses.shown("0.1", 387, withBuild = false))
        assertEquals("0.1 by 387", VersionPresses.shown("0.1", 387, withBuild = true))
    }
}
