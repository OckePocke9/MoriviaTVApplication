package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SharedStepTest {
    @Test
    fun firstSyncAfterSignInTakesTheAccountsCopyEvenWithChangesHere() {
        // Signed in a moment ago: the TV wrote its own defaults since (changedAt is newer), the account still wins.
        assertEquals(SharedStep.Take, sharedStep(theirsExist = true, theirAt = 1_000L, seenAt = 0L, changedAt = 5_000L, localEmpty = false))
    }

    @Test
    fun anEmptyTvAfterSignInNeverOverwritesTheAccount() {
        assertEquals(SharedStep.Take, sharedStep(theirsExist = true, theirAt = 1_000L, seenAt = 0L, changedAt = 0L, localEmpty = true))
    }

    @Test
    fun aChangeHereAfterAgreeingGoesUp() {
        assertEquals(SharedStep.Send, sharedStep(theirsExist = true, theirAt = 1_000L, seenAt = 1_000L, changedAt = 2_000L, localEmpty = false))
    }

    @Test
    fun aChangeOnAnotherTvComesHere() {
        assertEquals(SharedStep.Take, sharedStep(theirsExist = true, theirAt = 3_000L, seenAt = 1_000L, changedAt = 1_000L, localEmpty = false))
    }

    @Test
    fun anAccountWithNothingYetGetsThisTvsCopy() {
        assertEquals(SharedStep.Send, sharedStep(theirsExist = false, theirAt = 0L, seenAt = 0L, changedAt = 0L, localEmpty = false))
    }

    @Test
    fun nothingOnEitherSideDoesNothing() {
        assertEquals(SharedStep.Nothing, sharedStep(theirsExist = false, theirAt = 0L, seenAt = 0L, changedAt = 0L, localEmpty = true))
        assertEquals(SharedStep.Nothing, sharedStep(theirsExist = true, theirAt = 1_000L, seenAt = 1_000L, changedAt = 1_000L, localEmpty = false))
    }
}
