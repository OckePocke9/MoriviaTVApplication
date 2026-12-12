package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndCreditsTest {
    @Test
    fun creditsCountOnceReached() {
        EndCredits.note("tt0000001", 6_000_000L)
        assertFalse(EndCredits.reached("tt0000001", 5_999_000L))
        assertTrue(EndCredits.reached("tt0000001", 6_000_000L))
        EndCredits.forget("tt0000001")
        assertFalse(EndCredits.reached("tt0000001", 7_000_000L))
    }
}
