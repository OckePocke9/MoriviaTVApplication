package com.morivia.tv.design

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftLinesTest {
    private val closing = { _: String -> true }

    @Test
    fun aLineThatHasGoneStaysWhereItStoodWhileItCloses() {
        assertEquals(listOf("a", "b", "c"), mergeLeaving(listOf("a", "c"), listOf("a", "b", "c"), closing))
        assertEquals(listOf("a", "b"), mergeLeaving(listOf("a"), listOf("a", "b"), closing))
    }

    @Test
    fun aClosedLineIsGone() {
        assertEquals(listOf("a", "c"), mergeLeaving(listOf("a", "c"), listOf("a", "b", "c")) { false })
    }

    @Test
    fun aNewLineComesInItsOwnPlaceAndAMoveIsFollowed() {
        assertEquals(listOf("a", "n", "b"), mergeLeaving(listOf("a", "n", "b"), listOf("a", "b"), closing))
        assertEquals(listOf("b", "a"), mergeLeaving(listOf("b", "a"), listOf("a", "b"), closing))
    }

    @Test
    fun allLinesGoneAtOnceKeepTheirOrder() {
        assertEquals(listOf("a", "b", "c"), mergeLeaving(emptyList(), listOf("a", "b", "c"), closing))
    }
}
