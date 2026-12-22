package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A profile deleted on the TV while the account cannot be reached is retried and never comes back meanwhile (380). */
class PendingDeletesTest {
    @Test
    fun storedFormRoundTrips() {
        assertEquals(setOf(2, 5), PendingDeletes.decode(PendingDeletes.encode(setOf(5, 2))))
        assertEquals("2,5", PendingDeletes.encode(setOf(5, 2)))
        assertTrue(PendingDeletes.decode(null).isEmpty())
        assertTrue(PendingDeletes.decode("").isEmpty())
        assertEquals(setOf(3), PendingDeletes.decode("x, 3,0,-1"))
    }

    @Test
    fun failedRemovalStaysUntilTheAccountTakesIt() {
        var pending = PendingDeletes.added(emptySet(), 3)
        // Offline: the call fails and the number is kept for the next fetch.
        pending = PendingDeletes.answered(pending, 3, done = false)
        assertEquals(setOf(3), pending)
        // A later fetch tries again and the account takes it.
        pending = PendingDeletes.answered(pending, 3, done = true)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun pendingProfileIsNotBroughtBackByAFetch() {
        val rows = listOf(1 to "Profile 1", 2 to "Profile 2", 3 to "Test")
        val shown = PendingDeletes.withoutPending(rows, setOf(3)) { it.first }
        assertEquals(listOf(1 to "Profile 1", 2 to "Profile 2"), shown)
        // Nothing pending: every row as before.
        assertEquals(rows, PendingDeletes.withoutPending(rows, emptySet()) { it.first })
    }

    @Test
    fun severalRemovalsAreKeptApart() {
        var pending = PendingDeletes.added(PendingDeletes.added(emptySet(), 2), 4)
        pending = PendingDeletes.answered(pending, 2, done = true)
        assertEquals(setOf(4), pending)
        assertEquals(setOf(4), PendingDeletes.added(pending, 0))
    }
}
