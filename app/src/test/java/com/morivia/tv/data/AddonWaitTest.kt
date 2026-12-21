package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonWaitTest {
    @Test fun accountListAlreadyHereWaitsForNothing() {
        assertEquals(0L, AddonWait.forEntry(signedIn = true, listHere = true))
    }

    @Test fun firstEntryOnThisTvWaitsAShortWhileOnly() {
        val wait = AddonWait.forEntry(signedIn = true, listHere = false)
        assertTrue(wait in 1L..3_000L)
    }

    @Test fun withoutAnAccountNothingIsWaitedFor() {
        assertEquals(0L, AddonWait.forEntry(signedIn = false, listHere = false))
        assertEquals(0L, AddonWait.forEntry(signedIn = false, listHere = true))
    }
}
