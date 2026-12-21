package com.morivia.tv.profiles

/**
 * Up and Down in the profile editor: from the name down to the buttons, a section at a time, and through the
 * picture and colour grids a row at a time, keeping the column. Left and Right move within a grid's row.
 */
internal object EditorNavigation {
    enum class Section { NAME, INITIAL, PICTURES, THEME, COPY_SETTINGS, COPY_KEYS, PIN_LOCK, BUTTONS }

    /** The sections from the top down; the two copy rows only when there is another profile to copy from. */
    fun order(canCopy: Boolean): List<Section> =
        Section.entries.filter { canCopy || (it != Section.COPY_SETTINGS && it != Section.COPY_KEYS) }

    /** The section Down goes to after the last row of [section], or null at the bottom. */
    fun below(section: Section, canCopy: Boolean): Section? = order(canCopy).let { it.getOrNull(it.indexOf(section) + 1) }

    /** The section Up goes to from the first row of [section], or null at the top. */
    fun above(section: Section, canCopy: Boolean): Section? = order(canCopy).let { list ->
        list.indexOf(section).takeIf { it > 0 }?.let { list[it - 1] }
    }

    /** The item of a grid of [count] remembered for it: the one last in focus there on this visit, else the chosen one, else the first. */
    fun entry(lastFocused: Int, selected: Int, count: Int): Int = when {
        lastFocused in 0 until count -> lastFocused
        selected in 0 until count -> selected
        else -> 0
    }

    /** How many rows a grid of [count] items, [columns] to a row, has. */
    fun rows(count: Int, columns: Int): Int = (count + columns - 1) / columns

    /** The item at [column] of [row], or the last one of a shorter row. */
    fun itemAt(row: Int, column: Int, count: Int, columns: Int): Int =
        minOf(row * columns + column, minOf((row + 1) * columns, count) - 1)

    /** Down from [index]: the item under it on the next row, or null on the last row (Down then leaves the grid). */
    fun down(index: Int, count: Int, columns: Int): Int? {
        val row = index / columns
        return if (row + 1 < rows(count, columns)) itemAt(row + 1, index % columns, count, columns) else null
    }

    /** Up from [index]: the item over it on the row before, or null on the first row (Up then leaves the grid). */
    fun up(index: Int, count: Int, columns: Int): Int? {
        val row = index / columns
        return if (row > 0) itemAt(row - 1, index % columns, count, columns) else null
    }

    /**
     * Down into a grid from the section above: the very item last in focus there on this visit (each grid keeps its
     * own); before that, the first item (Amber, the first picture), not one under the chosen item.
     */
    @Suppress("UNUSED_PARAMETER")
    fun enterFromAbove(lastFocused: Int, selected: Int, count: Int, columns: Int): Int =
        entry(lastFocused, -1, count)

    /** Up into a grid from the section below: its last row, in the column of the item it remembers. */
    fun enterFromBelow(lastFocused: Int, selected: Int, count: Int, columns: Int): Int =
        itemAt(rows(count, columns) - 1, entry(lastFocused, selected, count) % columns, count, columns)

    /** The item before [index] on its row, or null at the row's start. */
    fun before(index: Int, columns: Int): Int? = (index - 1).takeIf { index % columns > 0 }

    /** The item after [index] on its row, or null at the row's end. */
    fun after(index: Int, count: Int, columns: Int): Int? = (index + 1).takeIf { index % columns < columns - 1 && it < count }
}
