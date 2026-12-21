package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRowsTest {
    private fun film(name: String, year: Int) = MetaPreview(id = "$name/$year", type = "movie", name = name, poster = "p", releaseInfo = "$year")

    // Cinemeta's own order for "batman".
    private val items = listOf(
        film("Batman Begins", 2005), film("Batman", 1989), film("The Batman", 2022), film("Batman Returns", 1992),
        film("Batman: Knightfall", 2026), film("Batman v Superman: Dawn of Justice", 2016), film("Batman", 1943),
        MetaPreview(id = "x", type = "movie", name = "Batman fan film", poster = null, releaseInfo = null),
    )

    @Test
    fun asTheyComeKeepsTheAddOnsOrder() {
        assertEquals(SearchGroup("movie", items), searchRow("movie", items))
    }

    @Test
    fun anEmptyRowIsLeftOut() {
        assertNull(searchRow("movie", emptyList()))
    }

    @Test
    fun everyWordMustBeInTheName() {
        assertTrue(matchesWords("lego batman", film("The Lego Batman Movie", 2017)))
        assertFalse(matchesWords("lego batman", film("Batman Begins", 2005)))
    }

    @Test
    fun accentsDoNotMatter() {
        assertEquals("amelie", core("Amélie"))
        assertEquals(core("amelie"), core("AMÉLIE"))
        assertEquals("batman", core("The Batman"))
    }

    private fun person(name: String, id: Int, photo: String? = "p") = MetaPreview(id = "tmdbperson:$id", type = TmdbStore.PERSON, name = name, poster = photo)

    @Test
    fun everyMatchingPersonShowsOnceInThePeopleSearchOrder() {
        val mixed = listOf(person("Adam Sandler", 19292))
        val search = listOf(person("Adam Sandler", 19292), person("Adam Sandler Jr", 5, photo = null), person("Sandler Adams", 7))
        val people = allPeople(mixed, search)
        assertEquals(listOf("tmdbperson:19292", "tmdbperson:5", "tmdbperson:7"), people.map { it.id })
    }

    @Test
    fun peopleFromTheMixedSearchAreKeptWhenThePeopleSearchMissesThem() {
        assertEquals(listOf("tmdbperson:1", "tmdbperson:2"), allPeople(listOf(person("B", 2)), listOf(person("A", 1))).map { it.id })
    }
}
