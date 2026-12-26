package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: the account's profile list is read at most every ten seconds. */
class ProfileListMemoryTest {
    private fun read(at: Long = 1_000, account: String = "a") = ProfileListMemory().apply { begin(); applied(account, setOf(1, 2), at) }

    @Test fun nothingReadYetIsNotRecent() = assertFalse(ProfileListMemory().recent("a", 0))

    @Test fun recentForTenSeconds() {
        val memory = read()
        assertTrue(memory.recent("a", 1_000) && memory.recent("a", 10_999))
        assertFalse(memory.recent("a", 11_000))
        assertEquals(setOf(1, 2), memory.numbers)
    }

    @Test fun aClockGoneBackIsNotRecent() = assertFalse(read().recent("a", 999))

    @Test fun onlyForTheSameAccount() {
        assertFalse(read().recent("b", 1_500))
        assertFalse(read().recent(null, 1_500))
    }

    @Test fun aReadThatFailsOrIsUnderWayDoesNotCount() {
        val memory = read()
        memory.begin()
        assertFalse(memory.recent("a", 1_500))
        memory.failed()
        memory.applied("a", setOf(1), 1_600)
        assertFalse(memory.recent("a", 1_700))
        memory.begin()
        memory.applied("a", setOf(1), 1_800)
        assertTrue(memory.recent("a", 1_900))
    }

    @Test fun aFailedSendOrSignOutForgetsIt() {
        val memory = read()
        memory.failed()
        assertFalse(memory.recent("a", 1_100))
    }
}
