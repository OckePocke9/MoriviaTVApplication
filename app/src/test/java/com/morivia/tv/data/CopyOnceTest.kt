package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-time copies from the services (390): marks, rounds after a disconnect, and what is kept between starts. */
class CopyOnceTest {
    @Test
    fun aCopyIsDoneOnceInItsRound() {
        val t = HoursTally()
        assertFalse(t.copied(HoursTally.STEP_POSITIONS, HoursTally.TRAKT))
        t.once += HoursTally.onceKey(HoursTally.STEP_POSITIONS, HoursTally.TRAKT, 0)
        assertTrue(t.copied(HoursTally.STEP_POSITIONS, HoursTally.TRAKT))
        // Another service and another step are their own.
        assertFalse(t.copied(HoursTally.STEP_POSITIONS, HoursTally.SIMKL))
        assertFalse(t.copied(HoursTally.STEP_LIBRARY, HoursTally.TRAKT))
    }

    @Test
    fun aDisconnectStartsANewRound() {
        val t = HoursTally()
        t.once += HoursTally.onceKey(HoursTally.STEP_LIBRARY, HoursTally.TRAKT, 0)
        t.again[HoursTally.TRAKT] = 1_700_000_000
        assertFalse(t.copied(HoursTally.STEP_LIBRARY, HoursTally.TRAKT))
        t.once += HoursTally.onceKey(HoursTally.STEP_LIBRARY, HoursTally.TRAKT, 1_700_000_000)
        assertTrue(t.copied(HoursTally.STEP_LIBRARY, HoursTally.TRAKT))
    }

    @Test
    fun hoursCountedIn389CountAsCopied() {
        val t = HoursTally()
        t.counted += HoursTally.SIMKL
        assertTrue(t.copied(HoursTally.STEP_HOURS, HoursTally.SIMKL))
        // Only the hours, and only until a new connection.
        assertFalse(t.copied(HoursTally.STEP_POSITIONS, HoursTally.SIMKL))
        t.again[HoursTally.SIMKL] = 5
        assertFalse(t.copied(HoursTally.STEP_HOURS, HoursTally.SIMKL))
    }

    @Test
    fun disconnectMarksAreRead() {
        assertEquals(HoursTally.TRAKT to 1_700_000_000L, HoursTally.againOf(HoursTally.againKey(HoursTally.TRAKT, 1_700_000_000)))
        assertNull(HoursTally.againOf("#once:lib:trakt:0"))
        assertNull(HoursTally.againOf("tt0000001"))
        // No mark is taken for a title, and none is longer than the account takes.
        assertFalse(HoursTally.valid(HoursTally.onceKey(HoursTally.STEP_HOURS, HoursTally.MDBLIST, 1_700_000_000)))
        assertTrue(HoursTally.onceKey(HoursTally.STEP_POSITIONS, HoursTally.MDBLIST, 1_700_000_000).length <= 80)
    }

    @Test
    fun marksAreKeptBetweenStarts() {
        val t = HoursTally()
        t.once += HoursTally.onceKey(HoursTally.STEP_POSITIONS, HoursTally.TRAKT, 0)
        t.again[HoursTally.MDBLIST] = 42
        val back = HoursTally.fromJson(t.toJson())
        assertTrue(back.copied(HoursTally.STEP_POSITIONS, HoursTally.TRAKT))
        assertEquals(42L, back.round(HoursTally.MDBLIST))
    }
}
