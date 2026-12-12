package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RemovedElsewhereTest {
    private fun entry(id: String, at: Long) = WatchEntry(
        videoId = id,
        title = MetaPreview(id = id, type = "movie", name = id, poster = null),
        season = null,
        episode = null,
        videoTitle = null,
        released = null,
        positionMs = 60_000,
        durationMs = 6_000_000,
        updatedAt = at,
    )

    @Test
    fun aTitleTheAccountHadAndHasNoLongerIsRemovedHere() {
        val here = listOf(entry("a", 100), entry("b", 100))
        assertEquals(listOf("a"), AccountSync.removedElsewhere(here, known = setOf("a", "b"), onAccount = setOf("b"), lastFetch = 500))
    }

    @Test
    fun aTitleTheAccountNeverHadIsStillWaitingToBeSent() {
        val here = listOf(entry("a", 100))
        assertEquals(emptyList<String>(), AccountSync.removedElsewhere(here, known = emptySet(), onAccount = emptySet(), lastFetch = 500))
    }

    @Test
    fun aTitleWatchedHereSinceTheLastFetchStays() {
        val here = listOf(entry("a", 900))
        assertEquals(emptyList<String>(), AccountSync.removedElsewhere(here, known = setOf("a"), onAccount = emptySet(), lastFetch = 500))
    }

    @Test
    fun nothingIsRemovedBeforeTheFirstFetch() {
        val here = listOf(entry("a", 100))
        assertEquals(emptyList<String>(), AccountSync.removedElsewhere(here, known = setOf("a"), onAccount = emptySet(), lastFetch = 0))
    }
}
