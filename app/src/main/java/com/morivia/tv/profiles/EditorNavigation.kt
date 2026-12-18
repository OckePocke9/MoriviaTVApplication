package com.morivia.tv.profiles

/**
 * Up and Down in the profile editor: one press moves one section, from the name down to the buttons, whatever row of
 * a grid focus is in. Left and Right walk through a grid's items in reading order, across its rows.
 */
internal object EditorNavigation {
    enum class Section { NAME, INITIAL, PICTURES, THEME, COPY_SETTINGS, COPY_KEYS, PIN_LOCK, BUTTONS }

    /** The sections from the top down; the two copy rows only when there is another profile to copy from. */
    fun order(canCopy: Boolean): List<Section> =
        Section.entries.filter { canCopy || (it != Section.COPY_SETTINGS && it != Section.COPY_KEYS) }

    /** The section Down goes to, or null at the bottom. */
    fun below(section: Section, canCopy: Boolean): Section? = order(canCopy).let { it.getOrNull(it.indexOf(section) + 1) }

    /** The section Up goes to, or null at the top. */
    fun above(section: Section, canCopy: Boolean): Section? = order(canCopy).let { list ->
        list.indexOf(section).takeIf { it > 0 }?.let { list[it - 1] }
    }

    /**
     * The item a grid of [count] items is entered on: the one last in focus there on this visit, else the chosen
     * one, else the first.
     */
    fun entry(lastFocused: Int, selected: Int, count: Int): Int = when {
        lastFocused in 0 until count -> lastFocused
        selected in 0 until count -> selected
        else -> 0
    }

    /** The item before [index] in reading order, or null at the first. */
    fun before(index: Int): Int? = (index - 1).takeIf { it >= 0 }

    /** The item after [index] in reading order, or null at the last of [count]. */
    fun after(index: Int, count: Int): Int? = (index + 1).takeIf { it < count }
}
