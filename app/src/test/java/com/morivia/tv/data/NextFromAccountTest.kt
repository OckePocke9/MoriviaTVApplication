package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: the next episode on every device of the account. */
class NextFromAccountTest {
    private fun mark(id: String, season: Int, episode: Int, at: Long) = SeriesMark(id, "series", season, episode, at)

    private fun video(season: Int, episode: Int, released: String? = "2020-01-01") =
        Video("tt1:$season:$episode", "Ep $episode", season, episode, null, null, released)

    private fun series(vararg videos: Video) = MetaDetail.parse(
        org.json.JSONObject().put("id", "tt1").put("type", "series").put("name", "Series"), "series", "Test",
    ).copy(videos = videos.toList())

    private val never: (String) -> Long = { Long.MIN_VALUE }

    @Test fun theNewestMarkOfEachSeriesCounts() {
        val newest = NextFromAccount.newest(listOf(mark("a", 1, 1, 10), mark("a", 1, 3, 30), mark("a", 1, 2, 20), mark("b", 1, 1, 40)))
        assertEquals(listOf("b" to 1, "a" to 3), newest.map { it.titleId to it.episode })
    }

    @Test fun ofASeasonMarkedAtOnceTheLastEpisodeCounts() {
        val newest = NextFromAccount.newest(listOf(mark("a", 1, 9, 10), mark("a", 2, 1, 10), mark("a", 1, 10, 10)))
        assertEquals(2 to 1, newest.single().let { it.season to it.episode })
    }

    @Test fun onlyWhatIsNewerThanThisTvShowsIsLookedUp() {
        val marks = listOf(mark("new", 1, 1, 50), mark("started", 1, 1, 50), mark("removed", 1, 1, 50), mark("before", 1, 1, 50))
        val shown = mapOf("started" to 60L, "removed" to 50L, "before" to 40L)
        val wanted = NextFromAccount.wanted(marks, { shown[it] ?: Long.MIN_VALUE }, emptyMap())
        assertEquals(setOf("new", "before"), wanted.map { it.titleId }.toSet())
    }

    @Test fun theSameMarkIsLookedUpOnceAndANewerOneAgain() {
        val first = mark("a", 1, 1, 10)
        val done = NextFromAccount.remember(emptyMap(), listOf(first))
        assertTrue(NextFromAccount.wanted(listOf(first), never, done).isEmpty())
        assertEquals(1, NextFromAccount.wanted(listOf(first, mark("a", 1, 2, 11)), never, done).size)
    }

    @Test fun noMoreThanThirtySeriesAreLookedUp() {
        val marks = (1..80).map { mark("t$it", 1, 1, it.toLong()) }
        val wanted = NextFromAccount.wanted(marks, never, emptyMap())
        assertEquals(30, wanted.size)
        assertEquals("t80", wanted.first().titleId)
        // The rest stay out also when the newest were looked up already.
        assertTrue(NextFromAccount.wanted(marks, never, NextFromAccount.remember(emptyMap(), wanted)).isEmpty())
    }

    @Test fun theEpisodeAfterTheWatchedOneComesNext() {
        val meta = series(video(1, 2), video(1, 1), video(2, 1), video(0, 1))
        assertEquals("tt1:1:2", meta.nextEpisode(video(1, 1), setOf("tt1:1:1"), emptySet(), false)?.id)
        assertEquals("tt1:2:1", meta.nextEpisode(video(1, 2), setOf("tt1:1:2"), emptySet(), false)?.id)
        // The last one, or a special: nothing.
        assertNull(meta.nextEpisode(video(2, 1), setOf("tt1:2:1"), emptySet(), false))
        assertNull(meta.nextEpisode(video(0, 1), setOf("tt1:0:1"), emptySet(), false))
    }

    @Test fun notWhenTheNextOneIsWatchedOrUnderWay() {
        val meta = series(video(1, 1), video(1, 2), video(1, 3))
        assertNull(meta.nextEpisode(video(1, 1), setOf("tt1:1:1", "tt1:1:2"), emptySet(), false))
        assertNull(meta.nextEpisode(video(1, 1), setOf("tt1:1:1"), setOf("tt1:1:2"), false))
    }

    @Test fun afterTheFurthestWatchedWhenThatIsChosen() {
        val meta = series(video(1, 1), video(1, 2), video(1, 3), video(1, 4))
        val watched = setOf("tt1:1:1", "tt1:1:3")
        assertEquals("tt1:1:4", meta.nextEpisode(video(1, 1), watched, emptySet(), true)?.id)
        assertEquals("tt1:1:2", meta.nextEpisode(video(1, 1), watched, emptySet(), false)?.id)
    }

    @Test fun anEpisodeNotOutYetComesTooAndIsHiddenByItsDate() {
        val meta = series(video(1, 1), video(1, 2, released = "2999-01-01"))
        val next = meta.nextEpisode(video(1, 1), setOf("tt1:1:1"), emptySet(), false)!!
        val entry = WatchEntry(next.id, meta.toPreview(), 1, 2, next.title, next.released, 0, 0, 5)
        assertTrue(entry.isNextUp && entry.unreleased)
    }
}
