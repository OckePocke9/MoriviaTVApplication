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
    fun noCellIsNarrowerThanItsLongestWord() {
        val w = evenGapWidths(listOf(150, 130, 170, 250, 200), 620, 16, listOf(150, 130, 170, 60, 40))
        assertTrue(w[0] == 150 && w[1] == 130 && w[2] == 170)
        assertTrue(w.sum() + 4 * 16 <= 620)
        // Not even the longest words fit: cut to one width as before.
        assertEquals(evenGapWidths(listOf(300, 300, 300), 620, 16), evenGapWidths(listOf(300, 300, 300), 620, 16, listOf(290, 290, 290)))
    }

    @Test
    fun noCells() {
        assertEquals(emptyList<Int>(), evenGapWidths(emptyList(), 620, 16))
    }
}
