package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Removing a PIN lock on the TV: a read of the account before it took the change does not bring the lock back (381). */
class AccountLocksTest {
    @Test
    fun followsTheAccountWhenNothingIsUnderWay() {
        assertEquals(true, AccountLocks.follow(lockedHere = false, lockedOnAccount = true, changing = false))
        assertEquals(false, AccountLocks.follow(lockedHere = true, lockedOnAccount = false, changing = false))
        assertNull(AccountLocks.follow(lockedHere = true, lockedOnAccount = true, changing = false))
        assertNull(AccountLocks.follow(lockedHere = false, lockedOnAccount = false, changing = false))
    }

    @Test
    fun aLockTakenAwayHereIsNotBroughtBackBeforeTheAccountAnswers() {
        // Remove PIN lock: open here already, still locked on the account until profile_pin_change is answered.
        assertNull(AccountLocks.follow(lockedHere = false, lockedOnAccount = true, changing = true))
    }

    @Test
    fun aLockSetHereIsNotTakenAwayBeforeTheAccountAnswers() {
        assertNull(AccountLocks.follow(lockedHere = true, lockedOnAccount = false, changing = true))
    }

    /** A first PIN chosen here does not go over one set on another TV meanwhile; with the old PIN given it is a change (395). */
    @Test
    fun aPinSetElsewhereMeanwhileIsAskedForFirst() {
        assertEquals(true, AccountLocks.lockedMeanwhile("1234", current = null, lockedOnAccount = true))
        assertEquals(false, AccountLocks.lockedMeanwhile("1234", current = "9999", lockedOnAccount = true))
        assertEquals(false, AccountLocks.lockedMeanwhile("1234", current = null, lockedOnAccount = false))
        assertEquals(false, AccountLocks.lockedMeanwhile(null, current = "9999", lockedOnAccount = true))
    }

    /** Only a change that may have been carried out without its answer is asked about; a refusal is an answer (395). */
    @Test
    fun aLostAnswerIsAskedAboutAndARefusalIsNot() {
        assertEquals(true, AccountLocks.answerLost(java.net.SocketTimeoutException()))
        assertEquals(true, AccountLocks.answerLost(java.io.IOException("unexpected end of stream")))
        assertEquals(true, AccountLocks.answerLost(AccountException("http", 503)))
        assertEquals(false, AccountLocks.answerLost(AccountException("bad_pin", 400)))
        assertEquals(false, AccountLocks.answerLost(AccountException("signed_out", 401)))
        assertEquals(false, AccountLocks.answerLost(IllegalStateException()))
    }

    /** A PIN set or taken away shows in the lock state; only a PIN that replaced another is asked with the new one (395). */
    @Test
    fun onlyAReplacedPinIsAskedWithTheNewOne() {
        assertEquals(true, AccountLocks.asksNewPin("1234", lockedBefore = true))
        assertEquals(false, AccountLocks.asksNewPin("1234", lockedBefore = false))
        assertEquals(false, AccountLocks.asksNewPin(null, lockedBefore = true))
    }
}
