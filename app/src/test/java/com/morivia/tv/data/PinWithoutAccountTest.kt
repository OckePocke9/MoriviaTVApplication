package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a PIN typed while the account does not answer is told (395). */
class PinWithoutAccountTest {
    @Test
    fun `an account's PIN not known here is not called wrong, and a lockout still shows`() {
        assertEquals(PinAnswer(false, unchecked = true), withoutAccount(accountPin = true, PinAnswer(false)))
        assertEquals(PinAnswer(false, 99L, unchecked = true), withoutAccount(accountPin = true, PinAnswer(false, 99L)))
    }

    @Test
    fun `the last right PIN opens, and a lock of this TV's own knows what is wrong`() {
        assertEquals(PinAnswer(true), withoutAccount(accountPin = true, PinAnswer(true)))
        assertEquals(PinAnswer(false), withoutAccount(accountPin = false, PinAnswer(false)))
    }
}
