package com.morivia.tv.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvCodeTest {
    private val now = TvCode.parseTime("2026-12-21T19:00:00+00:00")!!

    @Test fun readsTheServersTime() {
        assertEquals(now + 600_000L, TvCode.parseTime("2026-12-21T19:10:00.123456+00:00")!! - 123)
        assertEquals(now, TvCode.parseTime("2026-12-21T21:00:00+02:00"))
        assertEquals(now, TvCode.parseTime("2026-12-21 19:00:00Z"))
        assertNull(TvCode.parseTime("soon"))
    }

    @Test fun startGivesCodeLifeAndPace() {
        val s = TvCode.parseStart("""[{"code":"ABCD2345","expires_at":"2026-12-21T19:10:00+00:00","poll_interval_ms":2000}]""", now, now)!!
        assertEquals("ABCD2345", s.code)
        assertEquals(now + 600_000L, s.expiresAtMs)
        assertEquals(2_000L, s.pollMs)
    }

    @Test fun neverAskedMoreOftenThanEveryTwoSeconds() {
        val s = TvCode.parseStart("""{"code":"ABCD2345","expires_at":"2026-12-21T19:10:00Z","poll_interval_ms":500}""", now, now)!!
        assertEquals(2_000L, s.pollMs)
    }

    @Test fun aClockFarOffStillGivesAtMostTenMinutes() {
        val s = TvCode.parseStart("""[{"code":"ABCD2345","expires_at":"2027-01-01T00:00:00Z","poll_interval_ms":3000}]""", now, now)!!
        assertEquals(now + TvCode.LONGEST_MS, s.expiresAtMs)
        assertEquals(3_000L, s.pollMs)
        assertNull(TvCode.parseStart("[]", now, now))
    }

    /** Build 395: the life of a code is the server's own; the TV's time of day has no part in it. */
    @Test fun aCodeLivesTheServersTimeWhateverTheTvsClock() {
        val row = """[{"code":"ABCD2345","expires_at":"2026-12-21T19:10:00+00:00","poll_interval_ms":2000}]"""
        val end = TvCode.parseTime("2026-12-21T19:10:00Z")!!
        // Received 5,000 ms after the TV started, seven minutes before the server's end.
        assertEquals(5_000L + 7 * 60_000L, TvCode.parseStart(row, 5_000L, end - 7 * 60_000L)!!.expiresAtMs)
        // Without the server's own time, and with one that cannot be right for a new code: the ten minutes it gives.
        for (server in listOf(null, end, end + 7_200_000L)) assertEquals(5_000L + TvCode.LONGEST_MS, TvCode.parseStart(row, 5_000L, server)!!.expiresAtMs)
        assertEquals(5_000L + TvCode.LONGEST_MS, TvCode.parseStart("""{"code":"ABCD2345"}""", 5_000L, end)!!.expiresAtMs)
        assertTrue(TvCodeAhead.usable(TvCode.parseStart(row, 5_000L, null)!!.expiresAtMs, 5_000L))
    }

    @Test fun statusIsReadOnce() {
        assertEquals(TvCode.Status.Pending, TvCode.parseStatus("""[{"status":"pending","ticket":null}]"""))
        assertEquals(TvCode.Status.Approved("otp:x"), TvCode.parseStatus("""[{"status":"approved","ticket":"otp:x"}]"""))
        assertEquals(TvCode.Status.Pending, TvCode.parseStatus("""[{"status":"approved","ticket":null}]"""))
        assertEquals(TvCode.Status.Expired, TvCode.parseStatus("""[{"status":"expired","ticket":null}]"""))
        assertEquals(TvCode.Status.Expired, TvCode.parseStatus("""[{"status":"unknown","ticket":null}]"""))
    }

    @Test fun profileFetchTriesThreeTimes() = runBlocking {
        val gaps = mutableListOf<Long>()
        var calls = 0
        val third = tryTimes(3, 3_000L, { gaps += it }) { if (++calls < 3) error("no answer") }
        assertTrue(third)
        assertEquals(3, calls)
        assertEquals(listOf(3_000L, 3_000L), gaps)

        calls = 0
        gaps.clear()
        val never = tryTimes(3, 3_000L, { gaps += it }) { calls++; error("no answer") }
        assertFalse(never)
        assertEquals(3, calls)
        assertEquals(2, gaps.size)

        calls = 0
        assertTrue(tryTimes(3, 3_000L, { }) { calls++ })
        assertEquals(1, calls)
    }

    /** Who's watching asks for the profiles four times, with longer and longer pauses, and stops at the first answer (395). */
    @Test fun whosWatchingTriesWithGrowingPauses() = runBlocking {
        val gaps = mutableListOf<Long>()
        var calls = 0
        assertFalse(tryAfter(AccountSync.PROFILE_GAPS_MS, { gaps += it }) { calls++; error("no answer") })
        assertEquals(4, calls)
        assertEquals(listOf(2_000L, 4_000L, 6_000L), gaps)

        calls = 0
        gaps.clear()
        assertTrue(tryAfter(AccountSync.PROFILE_GAPS_MS, { gaps += it }) { if (++calls < 3) error("no answer") })
        assertEquals(3, calls)
        assertEquals(listOf(2_000L, 4_000L), gaps)
    }
}
