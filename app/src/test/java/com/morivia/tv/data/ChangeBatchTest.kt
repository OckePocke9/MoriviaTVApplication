package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangeBatchTest {
    @Test
    fun manyChangesCountAsOne() {
        val batch = ChangeBatch<List<String>>()
        batch.open(listOf("a"))
        assertTrue(batch.open)
        // Add-ons removed and installed one at a time in between: nothing is told until the end.
        assertTrue(batch.close(listOf("a", "b", "c")))
        assertFalse(batch.open)
    }

    @Test
    fun aListThatEndsAsItStartedIsNoChange() {
        val batch = ChangeBatch<List<String>>()
        batch.open(listOf("a", "b"))
        assertFalse(batch.close(listOf("a", "b")))
    }

    @Test
    fun onlyTheOutermostCloseAnswers() {
        val batch = ChangeBatch<List<String>>()
        batch.open(listOf("a"))
        batch.open(listOf("a", "b"))
        assertFalse(batch.close(listOf("a", "b")))
        assertTrue(batch.open)
        assertTrue(batch.close(listOf("a", "b")))
    }

    @Test
    fun aCloseWithoutOpenTellsNothing() {
        assertFalse(ChangeBatch<List<String>>().close(listOf("a")))
    }
}
