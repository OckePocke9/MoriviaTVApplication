package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenreFilterTest {
    @Test
    fun yearsAndDecadesAreNotGenres() {
        listOf("2024", "1990s", "90s", "2010-2019", "2010 – 2019", "80's").forEach { assertTrue(it, isYearOrEra(it)) }
        listOf("Action", "Sci-Fi", "Film-Noir", "Reality-TV", "Talk-Show").forEach { assertFalse(it, isYearOrEra(it)) }
    }
}
