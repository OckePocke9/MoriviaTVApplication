package com.morivia.tv.design

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftScrollTest {
    @Test
    fun anItemWellInViewDoesNotScroll() {
        assertEquals(0f, softScrollDistance(offset = 200f, size = 50f, containerSize = 500f, margin = 70f), 0f)
    }

    @Test
    fun anItemBelowScrollsUpWithRoomUnderIt() {
        // Its bottom at 480 plus 70 of room: 50 past the 500 in view.
        assertEquals(50f, softScrollDistance(offset = 430f, size = 50f, containerSize = 500f, margin = 70f), 0f)
    }

    @Test
    fun anItemAboveScrollsDownWithRoomOverIt() {
        assertEquals(-80f, softScrollDistance(offset = -10f, size = 50f, containerSize = 500f, margin = 70f), 0f)
    }

    @Test
    fun theRoomShrinksWhenTheItemIsAlmostAsTallAsTheView() {
        // Only 25 to spare on each side: the item ends up centred.
        assertEquals(-25f, softScrollDistance(offset = 0f, size = 450f, containerSize = 500f, margin = 70f), 0f)
    }
}
