package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeRenewalTest {
    @Test
    fun anExpiredCodeIsRenewedByItselfWhileOnScreen() {
        val r = CodeRenewal()
        assertTrue(r.onExpired(onScreen = true))
        assertEquals(1, r.count)
        assertFalse(CodeRenewal().onExpired(onScreen = false))
    }

    @Test
    fun stopsAfterSixInARow() {
        val r = CodeRenewal()
        repeat(CodeRenewal.MAX) { assertTrue(r.onExpired(true)) }
        assertFalse(r.onExpired(true))
        assertEquals(6, CodeRenewal.MAX)
    }

    @Test
    fun newCodePressedStartsTheCountAgain() {
        val r = CodeRenewal()
        repeat(CodeRenewal.MAX) { r.onExpired(true) }
        r.onManual()
        assertEquals(0, r.count)
        assertTrue(r.onExpired(true))
    }

    @Test
    fun noNewCodeStopsUntilNewCodeIsPressed() {
        val r = CodeRenewal()
        assertTrue(r.onExpired(true))
        r.onFetchFailed()
        assertFalse(r.onExpired(true))
        r.onManual()
        assertTrue(r.onExpired(true))
    }
}
