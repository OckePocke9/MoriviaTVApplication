package com.morivia.tv.profiles

import com.morivia.tv.profiles.EditorNavigation.Section
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorNavigationTest {
    // As in the editor: 13 pictures seven to a row, 12 colours six to a row (Amber 0, Crimson 2, Original 8).
    private val pictures = 13
    private val pictureColumns = 7
    private val colours = 12
    private val colourColumns = 6

    @Test
    fun sectionsGoInOrderWithTheCopyRows() {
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
        assertNull(EditorNavigation.above(Section.NAME, canCopy = true))
        assertNull(EditorNavigation.below(Section.BUTTONS, canCopy = true))
    }

    @Test
    fun downStepsThroughEveryRowKeepingTheColumn() {
        // From Crimson, Down goes to the colour under it, Original; from Original, Down leaves the grid.
        assertEquals(8, EditorNavigation.down(2, colours, colourColumns))
        assertNull(EditorNavigation.down(8, colours, colourColumns))
        // Up is the same in reverse.
        assertEquals(2, EditorNavigation.up(8, colours, colourColumns))
        assertNull(EditorNavigation.up(2, colours, colourColumns))
    }

    @Test
    fun aShorterLastRowTakesItsLastItem() {
        // The pictures' second row has six: from the seventh column, Down goes to the sixth.
        assertEquals(12, EditorNavigation.down(6, pictures, pictureColumns))
        assertEquals(3, EditorNavigation.up(10, pictures, pictureColumns))
    }

    @Test
    fun aGridIsEnteredOnTheRowNextToWhereFocusCameFromInTheRememberedColumn() {
        // Focus moved from Amber to Crimson, then Up out of the colours: back Down, Crimson again.
        assertEquals(2, EditorNavigation.enterFromAbove(lastFocused = 2, selected = 0, count = colours, columns = colourColumns))
        // Up from below lands on the last row, under the remembered colour: Original.
        assertEquals(8, EditorNavigation.enterFromBelow(lastFocused = 2, selected = 0, count = colours, columns = colourColumns))
        // Not yet visited, from above: the first item, whatever is chosen (Amber, not Original).
        assertEquals(0, EditorNavigation.enterFromAbove(lastFocused = -1, selected = 9, count = pictures, columns = pictureColumns))
        assertEquals(0, EditorNavigation.enterFromAbove(lastFocused = -1, selected = 8, count = colours, columns = colourColumns))
        // Last in focus on the second row (Original): back Down from above, Original itself.
        assertEquals(8, EditorNavigation.enterFromAbove(lastFocused = 8, selected = 0, count = colours, columns = colourColumns))
        // From below, not yet visited: the last row, in the chosen one's column; nothing chosen: the first column.
        assertEquals(7, EditorNavigation.enterFromBelow(lastFocused = -1, selected = -1, count = pictures, columns = pictureColumns))
    }

    @Test
    fun leftAndRightStayOnTheRow() {
        assertNull(EditorNavigation.after(5, colours, colourColumns))
        assertNull(EditorNavigation.before(6, colourColumns))
        assertEquals(7, EditorNavigation.after(6, colours, colourColumns))
        assertEquals(4, EditorNavigation.before(5, colourColumns))
        assertNull(EditorNavigation.after(12, pictures, pictureColumns))
    }

    @Test
    fun theRememberedItemIsTheLastFocusedElseTheChosenElseTheFirst() {
        assertEquals(7, EditorNavigation.entry(lastFocused = 7, selected = 3, count = 20))
        assertEquals(3, EditorNavigation.entry(lastFocused = -1, selected = 3, count = 20))
        assertEquals(0, EditorNavigation.entry(lastFocused = -1, selected = -1, count = 20))
    }
}
