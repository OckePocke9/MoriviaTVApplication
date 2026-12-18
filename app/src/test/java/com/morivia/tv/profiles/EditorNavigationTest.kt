package com.morivia.tv.profiles

import com.morivia.tv.profiles.EditorNavigation.Section
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorNavigationTest {
    @Test
    fun downGoesOneSectionAtATimeWithTheCopyRows() {
        val visited = generateSequence(Section.NAME) { EditorNavigation.below(it, canCopy = true) }.toList()
        assertEquals(
            listOf(
                Section.NAME, Section.INITIAL, Section.PICTURES, Section.THEME,
                Section.COPY_SETTINGS, Section.COPY_KEYS, Section.PIN_LOCK, Section.BUTTONS,
            ),
            visited,
        )
    }

    @Test
    fun withoutAnotherProfileTheCopyRowsAreSkipped() {
        assertEquals(Section.PIN_LOCK, EditorNavigation.below(Section.THEME, canCopy = false))
        assertEquals(Section.THEME, EditorNavigation.above(Section.PIN_LOCK, canCopy = false))
    }

    @Test
    fun upGoesBackTheSameWay() {
        for (canCopy in listOf(true, false)) {
            val down = generateSequence(Section.NAME) { EditorNavigation.below(it, canCopy) }.toList()
            val up = generateSequence(Section.BUTTONS) { EditorNavigation.above(it, canCopy) }.toList()
            assertEquals(down.reversed(), up)
        }
    }

    @Test
    fun nothingAboveTheNameOrBelowTheButtons() {
        assertNull(EditorNavigation.above(Section.NAME, canCopy = true))
        assertNull(EditorNavigation.below(Section.BUTTONS, canCopy = true))
    }

    @Test
    fun aGridIsEnteredWhereFocusLastWasElseOnTheChosenItem() {
        // Focus moved from Amber to Crimson without choosing it: back in the grid, Crimson again.
        assertEquals(7, EditorNavigation.entry(lastFocused = 7, selected = 3, count = 20))
        // Not yet visited: the chosen one.
        assertEquals(3, EditorNavigation.entry(lastFocused = -1, selected = 3, count = 20))
        // Nothing chosen in it (the initial is the picture): the first.
        assertEquals(0, EditorNavigation.entry(lastFocused = -1, selected = -1, count = 20))
        assertEquals(0, EditorNavigation.entry(lastFocused = 25, selected = 30, count = 20))
    }

    @Test
    fun leftAndRightWalkInReadingOrderAndStopAtTheEnds() {
        // From the end of the first row of ten to the start of the second, and back.
        assertEquals(10, EditorNavigation.after(9, count = 20))
        assertEquals(9, EditorNavigation.before(10))
        assertNull(EditorNavigation.before(0))
        assertNull(EditorNavigation.after(19, count = 20))
    }
}
