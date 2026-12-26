package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 395: a session is renewed when it runs out on the server, not when the TV's own clock is wrong. */
class SessionClockTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val given = 1_800_000_000_000L
    private val end = given + hour

    @Test fun aTvAheadOrBehindRenewsOnceAnHour() {
        for (off in listOf(0L, 15 * min, 2 * hour, 30 * hour, -15 * min, -2 * hour)) {
            val ahead = SessionCheck.clockAhead(given, given + off)
            assertEquals(off, ahead)
            assertTrue(SessionCheck.stillGood(end, ahead, given + off))
            assertTrue(SessionCheck.stillGood(end, ahead, given + off + 58 * min))
            assertFalse(SessionCheck.stillGood(end, ahead, given + off + 59 * min))
        }
    }

    @Test fun aSessionKeptFromBeforeIsJudgedAsBefore() {
        assertTrue(SessionCheck.stillGood(end, null, given))
        assertFalse(SessionCheck.stillGood(end, null, given + 2 * hour))
    }

    @Test fun aClockSetRightAfterwardsNeverKeepsATokenForLong() {
        // Two hours behind when the token came, right again now: renewed at once, and the difference is taken anew.
        assertFalse(SessionCheck.stillGood(end, -2 * hour, given + min))
    }

    @Test fun withoutTheServersTimeNothingIsKnown() {
        assertNull(SessionCheck.clockAhead(null, given))
        assertFalse(SessionCheck.stillGood(null, 0L, given))
    }
}
