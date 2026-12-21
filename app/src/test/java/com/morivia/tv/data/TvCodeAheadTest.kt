package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvCodeAheadTest {
    private val now = 1_000_000_000L
    private val min = 60_000L
    private val serverLife = 10 * min

    @Test fun shownOnlyWithFiveMinutesAndMarginLeft() {
        assertTrue(TvCodeAhead.usable(now + 5 * min + TvCodeAhead.MARGIN_MS, now))
        assertFalse(TvCodeAhead.usable(now + 5 * min + TvCodeAhead.MARGIN_MS - 1, now))
        assertFalse(TvCodeAhead.usable(now + 5 * min, now))
        assertTrue(TvCodeAhead.usable(now + serverLife, now))
    }

    @Test fun alwaysCountsDownFromFiveMinutes() {
        assertEquals(now + 5 * min, TvCodeAhead.shownUntil(now + serverLife, now))
        assertEquals(now + 5 * min, TvCodeAhead.shownUntil(now + 5 * min + TvCodeAhead.MARGIN_MS, now))
    }

    @Test fun neverShownPastTheServersEnd() = assertEquals(now + 2 * min, TvCodeAhead.shownUntil(now + 2 * min, now))

    @Test fun noCodeMakesOne() = assertTrue(TvCodeAhead.wantsNew(null, now, 0))

    @Test fun replacedBeforeItCanNoLongerBeShown() {
        assertFalse(TvCodeAhead.wantsNew(now + TvCodeAhead.REFRESH_BELOW_MS, now, 1))
        assertTrue(TvCodeAhead.wantsNew(now + TvCodeAhead.REFRESH_BELOW_MS - 1, now, 1))
        // Still showable while the next one is on its way.
        assertTrue(TvCodeAhead.usable(now + TvCodeAhead.REFRESH_BELOW_MS - 1, now))
    }

    @Test fun idleMenuStopsAfterTheCap() {
        assertTrue(TvCodeAhead.wantsNew(now + min, now, TvCodeAhead.IDLE_MAKES - 1))
        assertFalse(TvCodeAhead.wantsNew(now + min, now, TvCodeAhead.IDLE_MAKES))
        assertFalse(TvCodeAhead.wantsNew(null, now, TvCodeAhead.IDLE_MAKES))
    }

    /** An idle hour on the menu with ten-minute server codes: seven codes, about 4 min 20 s apart, then none. */
    @Test fun idleHourMakesSevenCodes() {
        val made = mutableListOf<Long>()
        var expires: Long? = null
        var t = now
        while (t < now + 60 * min) {
            if (TvCodeAhead.wantsNew(expires, t, made.size)) {
                made += t
                expires = t + serverLife
            }
            t += TvCodeAhead.CHECK_EVERY_MS
        }
        assertEquals(TvCodeAhead.IDLE_MAKES, made.size)
        made.zipWithNext { a, b -> assertTrue(b - a in (4 * min)..(5 * min)) }
    }

    @Test fun droppedOnLeaveUnlessApproved() {
        assertTrue(TvCodeAhead.dropOnLeave(approved = false))
        assertFalse(TvCodeAhead.dropOnLeave(approved = true))
    }
}
