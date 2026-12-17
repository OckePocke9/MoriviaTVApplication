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
}
