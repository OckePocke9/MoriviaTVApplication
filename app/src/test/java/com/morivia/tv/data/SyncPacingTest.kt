package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPacingTest {
    private val min = 60_000L

    private fun front() = SyncPacing().apply { inFront = true }

    @Test fun nothingBeforeTheProfilesFirstFetch() {
        val p = front()
        assertFalse(p.activity("a", 10 * min))
        assertFalse(p.periodic("a", 10 * min))
        assertFalse(p.panel("a", 10 * min))
        assertTrue(p.entry("a", 10 * min))
    }

    @Test fun entryOnceThenNotAgainForFiveMinutes() {
        val p = front()
        assertTrue(p.entry("a", 0))
        assertFalse(p.entry("a", 4 * min))
        assertTrue(p.entry("a", 5 * min))
    }

    @Test fun activityAtMostEveryTwoMinutes() {
        val p = front()
        p.entry("a", 0)
        assertFalse(p.activity("a", 1 * min))
        assertTrue(p.activity("a", 2 * min))
        assertFalse(p.activity("a", 3 * min))
        assertTrue(p.activity("a", 4 * min))
    }

    @Test fun periodicEveryFifteenMinutesAndOnlyInFront() {
        val p = front()
        p.entry("a", 0)
        assertTrue(p.periodic("a", 15 * min))
        p.inFront = false
        assertFalse(p.periodic("a", 30 * min))
        p.inFront = true
        assertTrue(p.periodic("a", 30 * min))
    }

    @Test fun nothingOnItsOwnWhilePlaying() {
        val p = front()
        p.entry("a", 0)
        p.playing = true
        assertFalse(p.periodic("a", 15 * min))
        assertFalse(p.activity("a", 15 * min))
        assertFalse(p.panel("a", 30 * min))
        p.playing = false
        assertTrue(p.periodic("a", 15 * min))
    }

    @Test fun panelOnlyAfterFifteenMinutes() {
        val p = front()
        p.entry("a", 0)
        assertFalse(p.panel("a", 14 * min))
        assertTrue(p.panel("a", 15 * min))
        assertFalse(p.activity("a", 16 * min))
    }

    @Test fun forcedAtMostEveryHalfMinute() {
        val p = front()
        assertTrue(p.forced("a", 0))
        assertFalse(p.forced("a", 29_000))
        assertTrue(p.forced("a", 30_000))
    }

    @Test fun anotherProfileStartsAfresh() {
        val p = front()
        p.entry("a", 0)
        assertTrue(p.entry("b", 1_000))
        assertTrue(p.forced("a", 2_000))
    }
}
