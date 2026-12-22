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
}
