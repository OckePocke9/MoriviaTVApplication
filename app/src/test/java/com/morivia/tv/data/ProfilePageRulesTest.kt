package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 378: the PIN rule (three wrong tries since 382, five minutes), the profile order and the name length. */
class ProfilePageRulesTest {
    private val now = 1_000_000L

    private fun wrong(times: Int, start: PinTries = PinTries()): PinTries =
        (1..times).fold(start) { t, _ -> PinRule.after(t, right = false, now = now) }

    @Test fun twoWrongTriesDoNotLock() {
        val t = wrong(2)
        assertEquals(2, t.fails)
        assertFalse(PinRule.blocked(t, now))
    }

    @Test fun theThirdWrongTryLocksForFiveMinutes() {
        val t = wrong(3)
        assertTrue(PinRule.blocked(t, now))
        assertEquals(now + 5 * 60_000L, t.blockedUntil)
        assertFalse(PinRule.blocked(t, now + 5 * 60_000L))
    }

    @Test fun theRightPinIsRefusedWhileLocked() {
        val locked = wrong(3)
        assertEquals(locked, PinRule.after(locked, right = true, now = now + 60_000L))
    }

    @Test fun aRightPinClearsTheCount() = assertEquals(PinTries(), PinRule.after(wrong(2), right = true, now = now))

    @Test fun afterTheLockTheCountStartsAgain() {
        val after = PinRule.after(wrong(3), right = false, now = now + 5 * 60_000L)
        assertEquals(1, after.fails)
        assertFalse(PinRule.blocked(after, now + 5 * 60_000L))
    }

    @Test fun theAccountOrderPutsPlacedProfilesFirst() =
        assertEquals(listOf(3, 1, 2, 4), accountOrder(listOf(1 to 1, 2 to null, 3 to 0, 4 to null)))

    @Test fun noOrderOnTheAccountIsByNumber() =
        assertEquals(listOf(1, 2, 3), accountOrder(listOf(2 to null, 3 to null, 1 to null)))

    @Test fun profilesNotInTheOrderKeepTheirPlaceAfterIt() =
        assertEquals(listOf("c", "a", "b", "d"), profileOrder(listOf("a", "b", "c", "d"), listOf("c", "a", "x")))

    @Test fun namesAreTwentyCharactersAtMost() = assertEquals(20, com.morivia.tv.profiles.NAME_MAX_LENGTH)
}
