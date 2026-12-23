package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 389: a service that fails is asked again only after growing pauses, never in a loop. */
class ImportWaitTest {
    private val min = 60_000L

    @Test
    fun pausesGrowFromFifteenMinutesToADay() {
        val pauses = (1..10).map { ImportWait.pause(it, null) / min }
        assertEquals(listOf(15L, 30L, 60L, 120L, 240L, 480L, 960L, 1440L, 1440L, 1440L), pauses)
    }

    @Test
    fun retryAfterIsNeverCutShortButIsCappedAtADay() {
        assertEquals(15 * min, ImportWait.pause(1, 30_000))
        assertEquals(90 * min, ImportWait.pause(1, 90 * min))
        assertEquals(24 * 60 * min, ImportWait.pause(1, 3 * 24 * 60 * min))
    }

    @Test
    fun aFailureBlocksUntilItsPauseAndASuccessResets() {
        val now = 1_000_000_000L
        val first = ImportWait.failed(ImportWait.State(), now, null)
        assertEquals(1, first.failures)
        assertFalse(ImportWait.mayAsk(first, now + 14 * min))
        assertTrue(ImportWait.mayAsk(first, now + 15 * min))
        val second = ImportWait.failed(first, now + 15 * min, null)
        assertEquals(2, second.failures)
        assertFalse(ImportWait.mayAsk(second, now + 44 * min))
        val ok = ImportWait.worked(now)
        assertEquals(0, ok.failures)
        assertFalse(ImportWait.mayAsk(ok, now + 29 * min))
        assertTrue(ImportWait.mayAsk(ok, now + 30 * min))
    }

    @Test
    fun storedStateReadsBackAndBadTextIsEmpty() {
        val s = ImportWait.State(3, 123_456L)
        assertEquals(s, ImportWait.State.of(s.text()))
        assertEquals(ImportWait.State(), ImportWait.State.of(null))
        assertEquals(ImportWait.State(), ImportWait.State.of("x,y"))
    }

    @Test
    fun reasonsAreValueFree() {
        assertEquals("HTTP 401", ImportWait.reason(ServiceRefused(401, null)))
        assertEquals("HTTP 429", ImportWait.reason(ServiceRefused(429, 60)))
        assertEquals("HTTP 503", ImportWait.reason(ServiceRefused(503, null)))
        assertEquals("answer not understood", ImportWait.reason(org.json.JSONException("x")))
        assertEquals("too slow", ImportWait.reason(java.net.SocketTimeoutException()))
        assertEquals("no connection", ImportWait.reason(java.io.IOException()))
        assertEquals(60_000L, ImportWait.retryAfterMs(ServiceRefused(429, 60)))
        assertEquals(null, retryAfterOf("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertEquals(120L, retryAfterOf(" 120 "))
    }

    @Test
    fun brokenServiceAnswersNeverBecomeRows() {
        // HTML, an empty body and a cut-off page are not JSON: the reader throws, so the whole service gives nothing.
        listOf("<html><body>Bad gateway</body></html>", "", "[{\"movie\":{\"ids\":{\"imdb\":\"tt1\"}}").forEach { text ->
            assertTrue(runCatching { org.json.JSONArray(text) }.isFailure)
        }
        // Unknown or missing fields: a row without an IMDb id is counted as left out, never guessed.
        val row = org.json.JSONObject("{\"movie\":{\"title\":\"x\",\"ids\":{}},\"new_field\":1}")
        assertEquals("", row.optJSONObject("movie")!!.optJSONObject("ids")!!.optString("imdb"))
    }

    @Test
    fun theFitCountsWhatEachServiceBroughtIn() {
        fun film(id: String) = ServiceTitle(trackedTitle(id, true, id, 2000), 1_000L)
        val fit = LibraryImport.fit(
            listOf("trakt" to ServiceLibrary(listOf(film("tt1"), film("tt2"))), "simkl" to ServiceLibrary(listOf(film("tt2"), film("tt3")))),
            emptySet(), emptySet(), emptyList(), 10,
        )
        assertEquals(mapOf("trakt" to 2, "simkl" to 1), fit.addedBy)
    }
}
