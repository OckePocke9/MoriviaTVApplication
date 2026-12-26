package com.morivia.tv.data

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Build 385: the fetch at a profile entry and the answer "too many requests", as the reference does them. */
class SyncLikeReferenceTest {

    // ---- Point 1: the profile list is tried again, the other parts fail on their own ----

    @Test fun listTriedThreeTimesThreeSecondsApart() = runBlocking {
        val sleeps = ArrayList<Long>()
        var tries = 0
        val ok = tryWhole(3, 3_000L, keepOn = { true }, sleep = { sleeps += it }) { tries++; error("offline") }
        assertFalse(ok)
        assertEquals(3, tries)
        assertEquals(listOf(3_000L, 3_000L), sleeps)
    }

    @Test fun listComesOnTheSecondTry() = runBlocking {
        var tries = 0
        val ok = tryWhole(3, 3_000L, keepOn = { true }, sleep = {}) { tries++; if (tries < 2) error("offline") }
        assertTrue(ok)
        assertEquals(2, tries)
    }

    @Test fun retriesStopWhenTheProfileChanges() = runBlocking {
        var wanted = true
        var tries = 0
        val ok = tryWhole(3, 3_000L, keepOn = { wanted }, sleep = { wanted = false }) { tries++; error("offline") }
        assertFalse(ok)
        assertEquals(1, tries)
    }

    @Test fun nothingTriedWhenNotWanted() = runBlocking {
        var tries = 0
        assertFalse(tryWhole(3, 3_000L, keepOn = { false }, sleep = {}) { tries++ })
        assertEquals(0, tries)
    }

    @Test fun aFailedPartDoesNotStopTheOthers() = runBlocking {
        val ran = ArrayList<String>()
        val failedNames = ArrayList<String>()
        val parts = FetchParts { name, _ -> failedNames += name }
        parts.run("Add-ons") { ran += "Add-ons" }
        parts.run("Library") { ran += "Library"; error("down") }
        parts.run("History") { ran += "History" }
        parts.run("Settings") { ran += "Settings" }
        assertEquals(listOf("Add-ons", "Library", "History", "Settings"), ran)
        assertEquals(listOf("Library"), failedNames)
        assertTrue(parts.failed)
    }

    @Test fun allPartsWellIsNotFailed() = runBlocking {
        val parts = FetchParts()
        parts.run("Add-ons") {}
        parts.run("Library") {}
        assertFalse(parts.failed)
    }

    // ---- Point 2: when an entry fetches ----

    @Test fun everyEntryFetchesUnlessOneSucceededUnderHalfAMinuteAgo() {
        val e = EntryFetch()
        assertEquals(EntryFetch.Answer.START, e.ask("a|1", 0))
        assertNull(e.ended("a|1", ok = true, now = 1_000))
        assertEquals(EntryFetch.Answer.SKIP, e.ask("a|1", 30_999))
        assertEquals(EntryFetch.Answer.START, e.ask("a|1", 31_000))
    }

    @Test fun aFailedFetchIsNoReasonToSkip() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        e.ended("a|1", ok = false, now = 1_000)
        assertEquals(EntryFetch.Answer.START, e.ask("a|1", 2_000))
    }

    @Test fun anotherProfileIsNotHeldBack() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        e.ended("a|1", ok = true, now = 1_000)
        assertEquals(EntryFetch.Answer.START, e.ask("a|2", 2_000))
    }

    @Test fun noSecondWhileOneRunsAndNoneAfterASuccessForTheSameProfile() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        assertEquals(EntryFetch.Answer.WAIT, e.ask("a|1", 500))
        assertNull(e.ended("a|1", ok = true, now = 1_000))
    }

    @Test fun oneMoreAfterAFailure() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        e.ask("a|1", 500)
        assertEquals("a|1", e.ended("a|1", ok = false, now = 1_000))
        assertEquals(EntryFetch.Answer.WAIT, e.ask("a|1", 1_100))
    }

    @Test fun oneMoreForTheProfileEnteredMeanwhile() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        e.ask("a|2", 500)
        assertEquals("a|2", e.ended("a|1", ok = true, now = 1_000))
        assertNull(e.ended("a|2", ok = true, now = 2_000))
        assertEquals(EntryFetch.Answer.SKIP, e.ask("a|2", 3_000))
    }

    @Test fun anotherAccountStartsAfresh() {
        val e = EntryFetch()
        e.ask("a|1", 0)
        e.ended("a|1", ok = true, now = 1_000)
        e.forget()
        assertEquals(EntryFetch.Answer.START, e.ask("a|1", 2_000))
    }

    // ---- Point 4: entry and Sync now read the whole history ----

    @Test fun fullFetchReadsEverythingWhenTurnedOn() {
        assertFalse(AccountSync.changesOnly(full = true, wholeOnFull = true, haveCursors = true, sinceWholeMs = 0))
        assertTrue(AccountSync.changesOnly(full = false, wholeOnFull = true, haveCursors = true, sinceWholeMs = 0))
    }

    @Test fun fullFetchReadsChangesWhenTurnedOff() {
        assertTrue(AccountSync.changesOnly(full = true, wholeOnFull = false, haveCursors = true, sinceWholeMs = 0))
        assertFalse(AccountSync.changesOnly(full = true, wholeOnFull = false, haveCursors = true, sinceWholeMs = 7L * 3600_000))
        assertFalse(AccountSync.changesOnly(full = false, wholeOnFull = false, haveCursors = false, sinceWholeMs = 0))
    }

    @Test fun turnedOnForThisBuild() = assertTrue(AccountSync.WHOLE_HISTORY_ON_FULL_FETCH)

    // ---- Point 3: too many requests ----

    private var now = 0L
    private val slept = ArrayList<Long>()

    @Before fun clock() {
        AccountCooldown.until = 0L
        AccountCooldown.clock = { now }
        AccountCooldown.sleep = { slept += it; now += it }
        AccountCooldown.jitter = { 400L }
    }

    @After fun reset() {
        AccountCooldown.until = 0L
        AccountCooldown.clock = { System.nanoTime() / 1_000_000 }
        AccountCooldown.sleep = { Thread.sleep(it) }
    }

    @Test fun retryAfterSecondsDateOrOneSecond() {
        assertEquals(5_000L, AccountCooldown.retryAfterMs("5", 0))
        assertEquals(0L, AccountCooldown.retryAfterMs("0", 0))
        assertEquals(1_000L, AccountCooldown.retryAfterMs(null, 0))
        assertEquals(1_000L, AccountCooldown.retryAfterMs("", 0))
        assertEquals(1_000L, AccountCooldown.retryAfterMs("soon", 0))
        assertEquals(1_000L, AccountCooldown.retryAfterMs("-3", 0))
        val at = 1_766_400_000_000L // Mon, 22 Dec 2025 10:40:00 GMT
        assertEquals(7_000L, AccountCooldown.retryAfterMs("Mon, 22 Dec 2025 10:40:07 GMT", at))
        assertEquals(0L, AccountCooldown.retryAfterMs("Mon, 22 Dec 2025 10:39:00 GMT", at))
    }

    @Test fun whatCountsAsSlowDown() {
        assertTrue(AccountCooldown.limited(429, hasRetryAfter = false))
        assertTrue(AccountCooldown.limited(503, hasRetryAfter = true))
        assertFalse(AccountCooldown.limited(503, hasRetryAfter = false))
        assertFalse(AccountCooldown.limited(500, hasRetryAfter = true))
    }

    @Test fun safeReads() {
        assertTrue(AccountCooldown.safeRead("GET", "/rest/v1/tv_sessions"))
        assertTrue(AccountCooldown.safeRead("HEAD", "/rest/v1/x"))
        assertTrue(AccountCooldown.safeRead("POST", "/rest/v1/rpc/sync_pull_profiles_v4"))
        assertTrue(AccountCooldown.safeRead("POST", "/rest/v1/rpc/sync_get_watched_items_delta_cursor"))
        assertTrue(AccountCooldown.safeRead("POST", "/rest/v1/rpc/get_sync_overview"))
        assertFalse(AccountCooldown.safeRead("POST", "/rest/v1/rpc/sync_push_profiles"))
        assertFalse(AccountCooldown.safeRead("POST", "/rest/v1/library"))
        assertFalse(AccountCooldown.safeRead("PATCH", "/rest/v1/library"))
        assertFalse(AccountCooldown.safeRead("DELETE", "/rest/v1/library"))
    }

    @Test fun signInPathsAreKnown() {
        assertTrue(AccountCooldown.signInPath("/auth/v1/token"))
        assertTrue(AccountCooldown.signInPath("/rest/v1/rpc/tv_start"))
        assertFalse(AccountCooldown.signInPath("/rest/v1/rpc/sync_pull_profiles"))
    }

    /** Sends [request] through the wait, to a server that answers from [answers] in turn; counts what reached it. */
    private class Chain(private val request: Request, private val answers: MutableList<Pair<Int, String?>>) {
        var calls = 0
        val client: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor(AccountCooldown)
            .addInterceptor { chain ->
                calls++
                val (code, after) = answers.removeAt(0)
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
                    .apply { if (after != null) header("Retry-After", after) }
                    .body("[]".toResponseBody("application/json".toMediaType())).build()
            }
            .build()
        fun send(): Response = client.newCall(request).execute()
    }

    private fun post(path: String) = Request.Builder().url("https://x.supabase.co$path").post("{}".toRequestBody()).build()
    private fun get(path: String) = Request.Builder().url("https://x.supabase.co$path").build()

    @Test fun aSafeReadIsAskedOnceMoreAfterTheWait() {
        val chain = Chain(post("/rest/v1/rpc/sync_pull_profiles_v4"), mutableListOf(429 to "2", 200 to null))
        val answer = chain.send()
        assertEquals(200, answer.code)
        assertEquals(2, chain.calls)
        assertEquals(listOf(2_400L), slept)
    }

    @Test fun onlyOnceMore() {
        val chain = Chain(get("/rest/v1/library"), mutableListOf(429 to null, 429 to null))
        assertEquals(429, chain.send().code)
        assertEquals(2, chain.calls)
    }

    @Test fun aWriteIsNeverSentTwiceButLaterRequestsWait() {
        val write = Chain(post("/rest/v1/rpc/sync_push_profiles"), mutableListOf(503 to "3"))
        assertEquals(503, write.send().code)
        assertEquals(1, write.calls)
        assertTrue(slept.isEmpty())
        now += 1_000
        val next = Chain(get("/rest/v1/library"), mutableListOf(200 to null))
        assertEquals(200, next.send().code)
        assertEquals(listOf(2_000L), slept)
    }

    @Test fun a503WithoutRetryAfterIsPassedOn() {
        val chain = Chain(get("/rest/v1/library"), mutableListOf(503 to null))
        assertEquals(503, chain.send().code)
        assertEquals(1, chain.calls)
        assertEquals(0L, AccountCooldown.until)
    }

    @Test fun signInWaitsLikeEveryOtherRequest() {
        AccountCooldown.until = 3_000L
        val chain = Chain(post("/auth/v1/token"), mutableListOf(200 to null))
        assertEquals(200, chain.send().code)
        assertEquals(1, chain.calls)
        assertEquals(listOf(3_000L), slept)
    }

    /** Build 395: with more than a few seconds left, what a viewer waits for is told so at once, and the server not asked. */
    @Test fun aViewerIsToldAtOnceInsteadOfKeptWaiting() {
        AccountCooldown.until = 60_000L
        val own = listOf(
            "/auth/v1/token?grant_type=password", "/auth/v1/signup", "/rest/v1/rpc/tv_start", "/rest/v1/rpc/tv_status",
            "/rest/v1/rpc/profile_pin_check", "/rest/v1/rpc/profile_pin_change",
        )
        for (path in own) {
            val chain = Chain(post(path), mutableListOf(200 to null))
            val answer = chain.send()
            assertEquals(path, 429, answer.code)
            assertEquals("60", answer.header("Retry-After"))
            assertEquals(0, chain.calls)
        }
        assertTrue(slept.isEmpty())
        assertEquals(60_000L, AccountCooldown.until)
        assertTrue(AccountCooldown.turnsAway())
        // Nobody stands waiting for these: they wait as before.
        for (path in listOf("/auth/v1/token?grant_type=refresh_token", "/rest/v1/rpc/tv_drop", "/rest/v1/rpc/sync_push_library")) {
            now = 0L; slept.clear()
            assertEquals(200, Chain(post(path), mutableListOf(200 to null)).send().code)
            assertEquals(listOf(60_000L), slept)
        }
    }

    @Test fun aFewSecondsAreStillWaitedFor() {
        AccountCooldown.until = AccountCooldown.VIEWER_WAITS_MS
        assertFalse(AccountCooldown.turnsAway())
        assertEquals(200, Chain(post("/rest/v1/rpc/tv_start"), mutableListOf(200 to null)).send().code)
        assertEquals(listOf(AccountCooldown.VIEWER_WAITS_MS), slept)
    }

    @Test fun withoutASlowDownSignInIsNeverHeldUp() {
        // No 429 / 503 with Retry-After has come: sign-in calls go at once, exactly as before 386.
        listOf("/auth/v1/token", "/rest/v1/rpc/tv_start", "/rest/v1/rpc/tv_status", "/auth/v1/signup").forEach { path ->
            val chain = Chain(post(path), mutableListOf(200 to null))
            assertEquals(200, chain.send().code)
            assertEquals(1, chain.calls)
        }
        assertTrue(slept.isEmpty())
        assertEquals(0L, AccountCooldown.until)
    }

    @Test fun aSignInSlowDownIsNeverAskedAgainButMakesOthersWait() {
        val code = Chain(post("/rest/v1/rpc/tv_start"), mutableListOf(429 to "5"))
        assertEquals(429, code.send().code)
        assertEquals(1, code.calls)
        assertTrue(slept.isEmpty())
        assertEquals(5_000L, AccountCooldown.until)
        val poll = Chain(post("/rest/v1/rpc/tv_status"), mutableListOf(200 to null))
        assertEquals(200, poll.send().code)
        assertEquals(listOf(5_000L), slept)
    }

    @Test fun aSessionCheckIsNotAskedAgainHereAlthoughItReads() {
        val check = Chain(get("/auth/v1/user"), mutableListOf(429 to null))
        assertEquals(429, check.send().code)
        assertEquals(1, check.calls)
        assertEquals(1_000L, AccountCooldown.until)
    }

    @Test fun aSignInFailureSaysTooMany() {
        assertTrue(AccountException("x", 429).tooMany)
        assertTrue(AccountException("x", 503, retryAfter = true).tooMany)
        assertFalse(AccountException("x", 503).tooMany)
        assertFalse(AccountException("x", 400).tooMany)
        assertFalse(AccountException("x").tooMany)
    }
}
