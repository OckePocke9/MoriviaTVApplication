package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesCompleteTest {
    private val today = "2026-12-14"
    private fun ep(e: Int, day: String, season: Int = 1) = Video("tt1:$season:$e", "E$e", season, e, null, null, day)
    private val show = listOf(ep(1, "2026-01-01"), ep(2, "2026-01-08"), ep(3, "2026-01-15"), ep(0, "2025-12-01", season = 0))

    @Test fun neverStartedIsNotComplete() = assertFalse(seriesComplete(show, emptySet(), today))

    @Test fun partlyWatchedIsNotComplete() = assertFalse(seriesComplete(show, setOf("tt1:1:1", "tt1:1:2"), today))

    @Test fun everyAiredEpisodeWatchedIsComplete() =
        assertTrue(seriesComplete(show + ep(4, "2027-02-01"), setOf("tt1:1:1", "tt1:1:2", "tt1:1:3"), today))

    @Test fun aNewAiredEpisodeUndoesIt() =
        assertFalse(seriesComplete(show + ep(4, "2026-12-10"), setOf("tt1:1:1", "tt1:1:2", "tt1:1:3"), today))

    @Test fun noAiredEpisodesIsNotComplete() = assertFalse(seriesComplete(listOf(ep(1, "2027-01-01")), emptySet(), today))
}
