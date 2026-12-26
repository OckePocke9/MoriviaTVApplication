package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a profile made here takes the place of what a deleted first profile left on the account (395). */
class NewFirstTest {
    private val sent = "v2|Anna|peach|cat"
    private val asked = NewFirst("a1", 1, taken = false, sent = sent)

    @Test
    fun `only the first profile of an account without profiles counts as new`() {
        assertTrue(NewFirst.becomes(first = true, onAccount = emptySet(), removing = emptySet()))
        assertFalse(NewFirst.becomes(first = false, onAccount = emptySet(), removing = emptySet()))
        assertFalse(NewFirst.becomes(first = true, onAccount = setOf(2), removing = emptySet()))
    }

    @Test
    fun `a profile whose removal has not gone through does not count as there`() {
        assertTrue(NewFirst.becomes(first = true, onAccount = setOf(1), removing = setOf(1)))
        assertFalse(NewFirst.becomes(first = true, onAccount = setOf(1, 3), removing = setOf(1)))
    }

    @Test
    fun `the account's list tells whether it got there`() {
        assertEquals(NewFirst.Answer.MISSING, asked.answer(emptyMap()))
        assertEquals(NewFirst.Answer.OURS, asked.answer(mapOf(1 to sent)))
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(mapOf(1 to "v2|Phone|original|")))
    }

    @Test
    fun `an account that has others too is never written over`() {
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(mapOf(1 to sent, 2 to "v2|Bo|original|")))
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(mapOf(2 to sent)))
    }

    @Test
    fun `a profile that was there before is never written over, however alike`() {
        assertEquals(NewFirst.Answer.ALIKE, asked.answer(mapOf(1 to sent), wasThere = true))
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(mapOf(1 to "v2|Phone|original|"), wasThere = true))
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(mapOf(1 to sent, 2 to "v2|Bo|original|"), wasThere = true))
        // Gone from the list again: not taken for a lost answer at the next fetch.
        assertEquals(NewFirst.Answer.NOT_OURS, asked.answer(emptyMap(), wasThere = true))
    }

    @Test
    fun `it is kept over a restart, whatever the name holds`() {
        val named = asked.copy(sent = "v2|A|B, C|peach|")
        assertEquals(named, NewFirst.of(named.text()))
        assertEquals(named.copy(taken = true), NewFirst.of(named.copy(taken = true).text()))
        assertNull(NewFirst.of(null))
        assertNull(NewFirst.of("a1|0|asked|x"))
        assertNull(NewFirst.of("a1|1|else|x"))
        assertNull(NewFirst.of("a1|1"))
    }
}
