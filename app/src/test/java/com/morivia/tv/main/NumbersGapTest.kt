package com.morivia.tv.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NumbersGapTest {
    @Test
    fun fittingCellsKeepTheirWidths() {
        assertEquals(listOf(60, 50, 70, 120, 90), evenGapWidths(listOf(60, 50, 70, 120, 90), 620, 16))
    }

    @Test
    fun tooWideCellsAreCutToOneWidthAndFit() {
        val w = evenGapWidths(listOf(100, 90, 80, 250, 200), 620, 16)
        assertEquals(listOf(100, 90, 80, 143, 143), w)
        assertTrue(w.sum() + 4 * 16 <= 620)
    }

    @Test
    fun noCells() {
        assertEquals(emptyList<Int>(), evenGapWidths(emptyList(), 620, 16))
    }
}
