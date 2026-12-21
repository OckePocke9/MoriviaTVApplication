package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestCarryTest {
    private fun title(id: String, type: String = "movie") = MetaPreview(id, type, "T $id", null)
    private fun saved(id: String, type: String = "movie") = SavedTitle(title(id, type), 1L)
    private fun entry(video: String, at: Long, duration: Long = 100L) =
        WatchEntry(video, title(video.substringBefore(':')), null, null, null, null, 10L, duration, at)

    private fun plan(guest: GuestCarry.Snapshot, lib: Set<String> = emptySet(), prog: Map<String, Long> = emptyMap(), seen: Set<String> = emptySet()) =
        GuestCarry.plan(guest, lib, prog, seen)

    @Test fun emptyGuestAddsNothingToAFullAccount() {
        val p = plan(GuestCarry.Snapshot(emptyList(), emptyList(), emptySet()), setOf("movie:a"), mapOf("a" to 5L), setOf("b"))
        assertTrue(p.library.isEmpty() && p.progress.isEmpty() && p.watched.isEmpty())
    }

    @Test fun fullGuestGoesWholeIntoAnEmptyAccount() {
        val guest = GuestCarry.Snapshot(listOf(saved("a"), saved("s", "series")), listOf(entry("m", 5L)), setOf("x", "s:1:2"))
        val p = plan(guest)
        assertEquals(2, p.library.size)
        assertEquals(1, p.progress.size)
        assertEquals(setOf("x", "s:1:2"), p.watched)
    }

    @Test fun theAccountWinsEveryOverlap() {
        val guest = GuestCarry.Snapshot(
            listOf(saved("a"), saved("b")),
            listOf(entry("old", 5L), entry("new", 50L), entry("done", 50L)),
            setOf("w", "playing"),
        )
        val p = plan(guest, lib = setOf("movie:a"), prog = mapOf("old" to 9L, "new" to 10L, "playing" to 1L), seen = setOf("done", "w"))
        assertEquals(listOf("b"), p.library.map { it.title.id })
        // Older than the account's position, or watched there: the account's stays.
        assertEquals(listOf("new"), p.progress.map { it.videoId })
        // Already watched there, or being played there: nothing sent.
        assertTrue(p.watched.isEmpty())
    }

    @Test fun nextUpPlaceholdersAreNotSent() {
        val p = plan(GuestCarry.Snapshot(emptyList(), listOf(entry("n", 5L, duration = 0L)), emptySet()))
        assertTrue(p.progress.isEmpty())
    }

    @Test fun watchedIdsSplitIntoTitleAndEpisode() {
        assertEquals(Triple("tt1", 2, 3), GuestCarry.parts("tt1:2:3"))
        assertEquals(Triple("tt1", null, null), GuestCarry.parts("tt1"))
        assertEquals(Triple("kitsu:5", 1, 4), GuestCarry.parts("kitsu:5:1:4"))
    }
}
