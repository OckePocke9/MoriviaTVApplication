package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinCheckableTest {
    @Test
    fun aLockOfThisTvIsAlwaysCheckedHere() {
        assertTrue(pinCheckableHere(accountPin = false, keptHash = "hash"))
        assertTrue(pinCheckableHere(accountPin = false, keptHash = null))
    }

    @Test
    fun anAccountLockIsCheckedHereOnlyWithAKeptPin() {
        assertTrue(pinCheckableHere(accountPin = true, keptHash = "hash"))
        assertFalse(pinCheckableHere(accountPin = true, keptHash = null))
    }

    @Test
    fun anUncheckedAnswerIsNeitherRightNorBlocked() {
        val answer = PinAnswer(false, unchecked = true)
        assertFalse(answer.ok)
        assertTrue(answer.blockedUntil == 0L)
    }
}
