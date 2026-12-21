package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverChoicesTest {
    private fun cat(type: String, id: String, genres: List<String> = emptyList(), years: List<String> = emptyList(), genreRequired: Boolean = false) =
        AddonCatalog(
            type, id, id,
            buildList {
                if (genres.isNotEmpty()) add(CatalogExtra("genre", genreRequired, genres))
                if (years.isNotEmpty()) add(CatalogExtra("year", false, years))
                add(CatalogExtra("skip", false, emptyList()))
            },
        )

    private val movieTop = cat("movie", "top", genres = listOf("Action", "Drama"))
    private val seriesTop = cat("series", "top", genres = listOf("Action", "Reality"))
    private val movieYear = cat("movie", "year", genres = listOf("2024", "2023", "2022"), genreRequired = true)
    private val movieDated = cat("movie", "dated", genres = listOf("Action"), years = listOf("2024", "2020"))
    private val all = listOf(movieTop, seriesTop, movieYear, movieDated)

    @Test
    fun oneTypeNothingElseReadsEachCatalogAsItIs() {
        val reads = discoverReads(all, setOf("movie"), emptySet(), emptySet())
        // The catalog that needs a genre takes no part without one.
        assertEquals(listOf(DiscoverRead(0, emptyMap()), DiscoverRead(3, emptyMap())), reads)
    }

    @Test
    fun bothTypesReadBoth() {
        val reads = discoverReads(all, setOf("movie", "series"), emptySet(), emptySet())
        assertEquals(listOf(0, 1, 3), reads.map { it.index })
    }

    @Test
    fun genresAreAnyOfThemAndOnlyWhereOffered() {
        val reads = discoverReads(all, setOf("movie", "series"), linkedSetOf("Drama", "Reality"), emptySet())
        assertEquals(listOf(DiscoverRead(0, mapOf("genre" to "Drama")), DiscoverRead(1, mapOf("genre" to "Reality"))), reads)
    }

    @Test
    fun aGenreOnlyOneTypeHasReadsOnlyThatType() {
        val reads = discoverReads(all, setOf("movie", "series"), setOf("Reality"), emptySet())
        assertEquals(listOf(DiscoverRead(1, mapOf("genre" to "Reality"))), reads)
    }

    @Test
    fun yearsUseTheYearChoiceOrTheYearCatalog() {
        val reads = discoverReads(all, setOf("movie"), emptySet(), linkedSetOf("2024", "2020"))
        assertEquals(
            setOf(DiscoverRead(2, mapOf("genre" to "2024")), DiscoverRead(3, mapOf("year" to "2024")), DiscoverRead(3, mapOf("year" to "2020"))),
            reads.toSet(),
        )
    }

    @Test
    fun aYearCatalogBesideAGenreKeepsItsTitlesByGenre() {
        val reads = discoverReads(all, setOf("movie"), setOf("Action"), setOf("2024"))
        assertEquals(
            setOf(DiscoverRead(2, mapOf("genre" to "2024"), setOf("Action")), DiscoverRead(3, mapOf("year" to "2024", "genre" to "Action"))),
            reads.toSet(),
        )
    }

    @Test
    fun noCatalogOffersTheCombinationGivesNoReads() {
        assertTrue(discoverReads(all, setOf("series"), setOf("Drama"), emptySet()).isEmpty())
    }

    @Test
    fun toggling() {
        assertEquals(setOf("a", "b"), toggled(setOf("a"), "b", keepOne = false))
        assertEquals(setOf("b"), toggled(setOf("a", "b"), "a", keepOne = false))
        assertEquals(emptySet<String>(), toggled(setOf("a"), "a", keepOne = false))
    }

    @Test
    fun theLastTypeStays() {
        assertNull(toggled(setOf("movie"), "movie", keepOne = true))
        assertEquals(setOf("series"), toggled(setOf("movie", "series"), "movie", keepOne = true))
    }

    @Test
    fun everyChoiceTickedReadsAsAll() {
        assertEquals(emptySet<String>(), asAll(setOf("Action", "Drama"), listOf("Action", "Drama")))
        assertEquals(setOf("Action"), asAll(setOf("Action"), listOf("Action", "Drama")))
    }

    @Test
    fun yearsInARowBecomeOneSpan() {
        assertEquals(listOf("2019–2022"), yearSpans(listOf("2022", "2021", "2020", "2019")))
        assertEquals(listOf("2024", "2020–2021", "1999"), yearSpans(listOf("2024", "2021", "2020", "1999")))
        assertEquals(listOf("2010s", "2005"), yearSpans(listOf("2010s", "2005")))
    }

    @Test
    fun upAndDownKeepTheColumn() {
        assertEquals(8, gridStep(2, 30, 6, down = true))
        assertEquals(2, gridStep(8, 30, 6, down = false))
        assertNull(gridStep(3, 30, 6, down = false))
    }

    @Test
    fun aShorterLastLineGivesItsLastCard() {
        // 26 cards: the last line holds 24 and 25.
        assertEquals(25, gridStep(22, 26, 6, down = true))
        assertEquals(24, gridStep(18, 26, 6, down = true))
        assertNull(gridStep(25, 26, 6, down = true))
    }

    @Test
    fun roundsReadTheLeastReadFirstAndAtMostEight() {
        val rounds = intArrayOf(1, 0, 2, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(listOf(1, 3, 4, 5, 6, 7, 8, 9), nextRound((0 until 10).toList(), rounds, 8))
    }

    @Test
    fun reEntryAlwaysOpensOnMovies() {
        assertEquals("movie", DISCOVER_OPENS_ON)
    }
}
