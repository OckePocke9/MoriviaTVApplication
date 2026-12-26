package com.morivia.tv.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A code page opened while the start menu's code is on its way waits for that one (395). */
class TvCodeComingTest {
    /** The page as it asks: the code on its way when it comes in time, else one of its own. Returns the calls made. */
    private suspend fun calls(onItsWay: Job?, held: () -> String?, before: Int, waitMs: Long): Pair<String, Int> {
        var made = before
        val code = if (TvCodeAhead.waitFor(onItsWay, waitMs)) held() else null
        return (code ?: "own".also { made++ }) to made
    }

    @Test fun theCodeOnItsWayIsUsedAndNoOtherIsAskedFor() = runBlocking {
        var held: String? = null
        val job = launch { delay(50); held = "ahead" }
        assertEquals("ahead" to 1, calls(job, { held }, 1, 2_000L))
    }

    @Test fun oneThatFailsLeavesThePageToAskItself() = runBlocking {
        val job = launch { delay(20) }
        assertEquals("own" to 2, calls(job, { null }, 1, 2_000L))
    }

    @Test fun theOneWaitedForCountsAsTheFirstTry() {
        assertEquals(1, TvCodeAhead.firstOwnTry(waited = false))
        assertEquals(2, TvCodeAhead.firstOwnTry(waited = true))
    }

    @Test fun noneOnItsWayIsNeverWaitedFor() = runBlocking {
        assertFalse(TvCodeAhead.waitFor(null))
        val done = launch { }
        done.join()
        assertFalse(TvCodeAhead.waitFor(done))
        assertEquals("own" to 1, calls(null, { null }, 0, 2_000L))
    }

    @Test fun aSlowOneIsWaitedForAtMostItsTimeAndGoesOn() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val job = launch { gate.await() }
        assertFalse(TvCodeAhead.waitFor(job, 60L))
        // Still on its way: it becomes the code kept ready, as before.
        assertTrue(job.isActive)
        gate.complete(Unit)
        job.join()
    }
}
