package com.morivia.tv.data

/**
 * A profile's numbers on its first-time page as counted on this TV (389), kept per profile. One not counted yet is
 * null (395): with an account a list is counted only once it has come from there.
 */
data class ProfileTotals(
    val addons: Int? = null,
    val plugins: Int? = null,
    val library: Int? = null,
    val progress: Int? = null,
    val hours: Int? = null,
) {
    /**
     * These numbers after [now] was counted: a list that has come ([come]) takes the new count, any other keeps the
     * number it had, so a list still empty here never says 0 for something the account has. Hours go with the Library.
     */
    fun after(now: ProfileTotals, come: ListsCome): ProfileTotals = ProfileTotals(
        addons = if (come.addons) now.addons else addons,
        plugins = if (come.plugins) now.plugins else plugins,
        library = if (come.library) now.library else library,
        progress = if (come.progress) now.progress else progress,
        hours = if (come.library) now.hours else hours,
    )

    companion object {
        /**
         * Library on the page: this TV's count, else the account's own number, which does not know yet of the
         * [guestTitles] on their way there from use without an account. Null, a dash, until either is known.
         */
        fun libraryShown(counted: Int?, account: Int?, guestTitles: Int): Int? = counted ?: account?.let { maxOf(it, guestTitles) }
    }
}

/** Which of one profile's lists this TV has: without an account all of them, else those fetched since the sign-in (395). */
data class ListsCome(val addons: Boolean, val plugins: Boolean, val library: Boolean, val progress: Boolean) {
    val any: Boolean get() = addons || plugins || library || progress

    companion object {
        val ALL = ListsCome(addons = true, plugins = true, library = true, progress = true)
    }
}
