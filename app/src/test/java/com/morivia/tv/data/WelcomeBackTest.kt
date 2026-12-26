package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Build 395: which profiles are greeted with Welcome back. */
class WelcomeBackTest {
    @Test
    fun theProfilesOnTheAccountAtSignInAreBack() {
        assertNull(WelcomeBack.firstList(emptyList(), ready = false, atStart = false, answered = true))
        assertEquals(setOf("a", "b"), WelcomeBack.firstList(listOf("a", "b"), ready = true, atStart = false, answered = true))
    }

    @Test
    fun afterASignUpNoProfileIsBack() {
        assertEquals(emptySet<String>(), WelcomeBack.firstList(emptyList(), ready = true, atStart = false, answered = true))
    }

    @Test
    fun anUnansweredListSaysNothingUntilItComes() {
        assertNull(WelcomeBack.firstList(emptyList(), ready = true, atStart = false, answered = false))
        assertEquals(setOf("a"), WelcomeBack.firstList(listOf("a"), ready = true, atStart = false, answered = false))
        // Closed before the first list came: the start waits for it too.
        assertNull(WelcomeBack.firstList(emptyList(), ready = false, atStart = true, answered = true))
        assertEquals(setOf("a"), WelcomeBack.firstList(listOf("a"), ready = false, atStart = true, answered = true))
    }
}
