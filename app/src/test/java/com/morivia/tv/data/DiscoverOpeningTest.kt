package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverOpeningTest {
    private val discover = "DISCOVER"

    @Test
    fun comingFromAnotherPageIsAnOpening() {
        assertTrue(isDiscoverOpening("HOME", discover, discover))
        assertTrue(isDiscoverOpening("SEARCH", discover, discover))
        assertTrue(isDiscoverOpening("SETTINGS", discover, discover))
    }

    @Test
    fun theFirstPageShownIsAnOpening() {
        assertTrue(isDiscoverOpening(null, discover, discover))
    }

    @Test
    fun stayingOnDiscoverIsNoOpening() {
        // Back from a title, a filter list closing, the side menu opening and closing: the page stays Discover.
        assertFalse(isDiscoverOpening(discover, discover, discover))
    }

    @Test
    fun leavingDiscoverIsNoOpening() {
        assertFalse(isDiscoverOpening(discover, "MOVIES", discover))
        assertFalse(isDiscoverOpening("HOME", "MOVIES", discover))
    }

    @Test
    fun discoverAlwaysOpensOnMovies() {
        assertEquals("movie", DISCOVER_OPENS_ON)
    }
}
