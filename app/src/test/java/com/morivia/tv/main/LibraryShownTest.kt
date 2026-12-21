package com.morivia.tv.main

import com.morivia.tv.data.MetaPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Library's titles, worked out away from the screen, are the very ones in the very order it showed before. */
class LibraryShownTest {
    private fun t(id: String, type: String, name: String, year: String?, rating: String?, vararg genres: String) =
        MetaPreview(id, type, name, null, releaseInfo = year, imdbRating = rating, genres = genres.toList())

    private val items = listOf(
        t("a", "movie", "Dune", "2021", "8.0", "Sci-Fi", "Adventure"),
        t("b", "series", "dexter", "2006–2013", "8.6", "Crime", "Drama"),
        t("c", "movie", "Alien", "1979", "8.5", "Horror", "Sci-Fi"),
        t("d", "series", "Andor", "2022–", null, "Sci-Fi", "Drama"),
        t("e", "movie", "alien", "1979", "7.0", "Horror"),
        t("f", "movie", "Heat", null, "8.3", "Crime"),
    )
    private val added = mapOf("a" to 5L, "b" to 9L, "c" to 1L, "d" to 7L, "e" to 3L, "f" to 7L)
    private val watched = setOf("b", "c")

    /** The Library before 359, one genre, one year and one kind at a time, as it was written then. */
    private fun before(type: LibraryType, sort: LibrarySort, genre: String, year: String, seen: String, addedAt: Map<String, Long>?): List<MetaPreview> {
        val ofType = items.filter { type.type == null || it.type == type.type }
        val list = ofType
            .filter { genre.isEmpty() || genre in it.genres }
            .filter { year.isEmpty() || it.releaseInfo?.startsWith(year) == true }
            .filter { seen.isEmpty() || (it.id in watched) == (seen == "yes") }
        return when (sort) {
            LibrarySort.Added -> if (addedAt == null) list else list.sortedByDescending { addedAt[it.id] }
            LibrarySort.Name -> list.sortedBy { it.name.lowercase() }
            LibrarySort.NameBack -> list.sortedByDescending { it.name.lowercase() }
            LibrarySort.Year -> list.sortedByDescending { it.releaseInfo?.take(4) ?: "" }
            LibrarySort.Rating -> list.sortedByDescending { it.imdbRating?.toFloatOrNull() ?: 0f }
        }
    }

    @Test
    fun oneChoiceEachGivesTheSameTitlesInTheSameOrder() {
        val genres = listOf("") + items.flatMap { it.genres }.distinct()
        val years = listOf("", "2021", "1979", "2006", "2022", "1999")
        for (addedAt in listOf(added, null)) for (type in LibraryType.entries) for (sort in LibrarySort.entries)
            for (genre in genres) for (year in years) for (seen in listOf("", "yes", "no")) {
                val filters = LibraryFilters(setOfNotNull(type.type), setOfNotNull(genre.ifEmpty { null }), setOfNotNull(year.ifEmpty { null }))
                assertEquals(
                    "$type $sort $genre $year $seen ${addedAt != null}",
                    before(type, sort, genre, year, seen, addedAt),
                    libraryShown(items, addedAt, filters, seen, sort) { it in watched },
                )
            }
    }

    @Test
    fun bothKindsOrNoneIsAll() {
        val all = libraryShown(items, null, LibraryFilters(), "", LibrarySort.Added) { false }
        assertEquals(items, all)
        assertEquals(all, libraryShown(items, null, LibraryFilters(types = setOf("movie", "series")), "", LibrarySort.Added) { false })
        assertTrue(allTypes(emptySet()))
        assertTrue(allTypes(setOf("series", "movie")))
        assertEquals(false, allTypes(setOf("movie")))
    }

    @Test
    fun ticksAreJoined() {
        val two = libraryShown(items, null, LibraryFilters(genres = setOf("Crime", "Horror")), "", LibrarySort.Added) { false }
        assertEquals(listOf("b", "c", "e", "f"), two.map { it.id })
        val years = libraryShown(items, null, LibraryFilters(years = setOf("1979", "2022")), "", LibrarySort.Added) { false }
        assertEquals(listOf("c", "d", "e"), years.map { it.id })
        val both = libraryShown(items, null, LibraryFilters(setOf("movie"), setOf("Sci-Fi"), setOf("2021", "1979")), "", LibrarySort.Name) { false }
        assertEquals(listOf("c", "a"), both.map { it.id })
    }

    @Test
    fun offeredGenresAndYearsFollowTheKind() {
        assertEquals(listOf("Adventure", "Crime", "Horror", "Sci-Fi"), libraryGenres(items, setOf("movie")))
        assertEquals(listOf("2022", "2006"), libraryYears(items, setOf("series")))
        assertEquals(listOf("2022", "2021", "2006", "1979"), libraryYears(items, emptySet()))
    }

    @Test
    fun onlyWhatTheLibraryHasIsOffered() {
        val movies = items.filter { it.type == "movie" }
        assertEquals(listOf("movie", "series"), libraryKinds(items))
        assertEquals(listOf("movie"), libraryKinds(movies))
        assertEquals(emptyList<String>(), libraryKinds(emptyList()))
        // Another list: ticks it has no titles for are dropped, the rest stay.
        val kept = pruneFilters(movies, LibraryFilters(setOf("movie", "series"), setOf("Crime", "Drama"), setOf("1979", "2022")))
        assertEquals(LibraryFilters(setOf("movie"), setOf("Crime"), setOf("1979")), kept)
        // Defaults stay all.
        assertEquals(LibraryFilters(), pruneFilters(items, LibraryFilters()))
    }

    @Test
    fun theViewHoldsSortAndWatched() {
        val v = LibraryView(LibraryFilters(), LibrarySort.Added, "")
        assertEquals(LibrarySort.Name, v.copy(sort = LibrarySort.Name).sort)
        assertEquals(listOf("c", "e"), libraryShown(items, null, LibraryFilters(genres = setOf("Horror")), "", LibrarySort.Added) { false }.map { it.id })
        assertEquals(listOf("c"), libraryShown(items, null, LibraryFilters(genres = setOf("Horror")), "yes", LibrarySort.Added) { it in watched }.map { it.id })
    }

    @Test
    fun theLibrariesOfferedComeInTheirOrder() {
        assertEquals(listOf("morivia"), libraryChoices(emptySet()))
        assertEquals(listOf("trakt", "morivia"), libraryChoices(setOf("trakt")))
        assertEquals(listOf("trakt", "mdblist", "morivia"), libraryChoices(setOf("mdblist", "trakt")))
        assertEquals(listOf("trakt", "simkl", "mdblist", "morivia"), libraryChoices(setOf("simkl", "mdblist", "trakt")))
    }

    @Test
    fun onlyTheChosenLibraryIsShown() {
        // Morivia chosen: Morivia's own library, whatever is connected.
        assertEquals("morivia", libraryShownSource("morivia", setOf("trakt", "simkl")))
        // A connected service chosen: that one, never another.
        assertEquals("simkl", libraryShownSource("simkl", setOf("trakt", "simkl")))
        assertEquals("trakt", libraryShownSource("trakt", setOf("trakt", "simkl", "mdblist")))
        // The chosen one is no longer connected: the next connected one after it, else Morivia's own.
        assertEquals("mdblist", libraryShownSource("simkl", setOf("trakt", "mdblist")))
        assertEquals("morivia", libraryShownSource("mdblist", setOf("trakt")))
        assertEquals("morivia", libraryShownSource("trakt", emptySet()))
    }
}
