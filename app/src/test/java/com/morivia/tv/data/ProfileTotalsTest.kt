package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first-time page's numbers with an account that answers late (395). */
class ProfileTotalsTest {
    private val none = ListsCome(addons = false, plugins = false, library = false, progress = false)
    private val empty = ProfileTotals(addons = 0, plugins = 0, library = 0, progress = 0, hours = 0)
    private val whole = ProfileTotals(addons = 2, plugins = 1, library = 4, progress = 2, hours = 7)

    // Nothing has come: the empty lists here say nothing, so the account's numbers and the dash stand.
    @Test fun nothingComeCountsNothing() {
        assertEquals(ProfileTotals(), ProfileTotals().after(empty, none))
        assertFalse(none.any)
    }

    // The Library has come and the positions have not: Continue Watching is still not counted.
    @Test fun latePositionsAreNotZero() {
        val come = none.copy(addons = true, library = true)
        val shown = ProfileTotals().after(whole.copy(plugins = 0, progress = 0), come)
        assertEquals(2, shown.addons)
        assertEquals(4, shown.library)
        assertEquals(7, shown.hours)
        assertNull(shown.plugins)
        assertNull(shown.progress)
        assertTrue(come.any)
        assertEquals(whole, shown.after(whole, ListsCome.ALL))
    }

    // Positions come before a slow Library: the row is counted, the Library is left to the account's number.
    @Test fun lateLibraryIsNotZero() {
        val shown = ProfileTotals().after(whole.copy(library = 0), none.copy(progress = true))
        assertEquals(2, shown.progress)
        assertNull(shown.library)
        assertNull(shown.hours)
    }

    // Numbers kept from an earlier opening stand until their list has come again.
    @Test fun keptNumbersStay() {
        assertEquals(whole, whole.after(empty, none))
        assertEquals(whole.copy(progress = 3), whole.after(empty.copy(progress = 3), none.copy(progress = true)))
    }

    // A new profile with nothing in it: every list has come, all are 0.
    @Test fun emptyProfileIsZero() = assertEquals(empty, ProfileTotals().after(empty, ListsCome.ALL))

    // Hours not known again are a dash as before, not the number of last time.
    @Test fun hoursFollowTheCount() = assertNull(whole.after(whole.copy(hours = null), ListsCome.ALL).hours)

    // A guest's saved title counts from the first look; this TV's own count wins; no answer is a dash.
    @Test fun libraryWithAGuestsTitles() {
        assertEquals(1, ProfileTotals.libraryShown(counted = null, account = 0, guestTitles = 1))
        assertEquals(4, ProfileTotals.libraryShown(counted = null, account = 4, guestTitles = 1))
        assertEquals(5, ProfileTotals.libraryShown(counted = 5, account = 4, guestTitles = 1))
        assertEquals(0, ProfileTotals.libraryShown(counted = 0, account = 3, guestTitles = 0))
        assertNull(ProfileTotals.libraryShown(counted = null, account = null, guestTitles = 1))
    }
}
