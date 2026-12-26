package com.morivia.tv.data

import com.morivia.tv.data.SessionCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test

class SessionCheckTest {
    private val me = "11111111-2222-3333-4444-555555555555"
    private val user = """{"id":"$me","email":"viewer@example.com"}"""

    @Test fun accountExists() = assertEquals(Verdict.ALIVE, SessionCheck.verdict(200, user, me))

    @Test fun accountGone() {
        assertEquals(Verdict.GONE, SessionCheck.verdict(401, "", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(403, """{"error_code":"user_not_found"}""", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(404, """{"msg":"User not found"}""", me))
    }

    @Test fun anotherAccountOrNoEmailIsGone() {
        assertEquals(Verdict.GONE, SessionCheck.verdict(200, """{"id":"other","email":"a@b.c"}""", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(200, """{"id":"$me","email":""}""", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(200, """{"id":"$me"}""", me))
    }

    @Test fun networkErrorOrTimeoutKeeps() = assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(null, null, me))

    @Test fun serverErrorKeeps() {
        listOf(500, 502, 503, 504, 408, 429).forEach { assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(it, "", me)) }
    }

    @Test fun unreadableAnswerKeeps() {
        assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(200, "<html>", me))
        assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(200, "{}", me))
    }

    @Test fun aProxys403OrA404WithoutReasonKeeps() {
        assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(403, "<html>Forbidden</html>", me))
        assertEquals(Verdict.UNKNOWN, SessionCheck.verdict(404, "", me))
    }

    @Test fun onlyAnEndedSessionEndsTheRenewal() {
        assertTrue(SessionCheck.refreshRefused(400, """{"error":"invalid_grant","error_description":"Invalid Refresh Token: Refresh Token Not Found"}"""))
        assertTrue(SessionCheck.refreshRefused(401, """{"error_code":"session_not_found"}"""))
        assertTrue(SessionCheck.refreshRefused(400, """{"error_code":"refresh_token_already_used"}"""))
        assertFalse(SessionCheck.refreshRefused(403, "<html>Forbidden</html>"))
        assertFalse(SessionCheck.refreshRefused(408, """{"error":"invalid_grant"}"""))
        assertFalse(SessionCheck.refreshRefused(429, """{"error":"invalid_grant"}"""))
        assertFalse(SessionCheck.refreshRefused(500, """{"error":"invalid_grant"}"""))
        assertFalse(SessionCheck.refreshRefused(400, """{"error":"validation_failed"}"""))
    }

    @Test fun anExpiredTokenIsRenewedFirst() {
        assertTrue(SessionCheck.tokenRanOut(401, null))
        assertTrue(SessionCheck.tokenRanOut(403, """{"code":403,"error_code":"bad_jwt","msg":"invalid JWT: unable to parse or verify signature, token has invalid claims: token is expired"}"""))
        assertFalse(SessionCheck.tokenRanOut(403, "<html>Forbidden</html>"))
        assertFalse(SessionCheck.tokenRanOut(403, """{"error_code":"user_not_found"}"""))
        assertFalse(SessionCheck.tokenRanOut(200, null))
        assertFalse(SessionCheck.tokenRanOut(null, null))
    }

    private val expired = 403 to """{"code":403,"error_code":"bad_jwt","msg":"invalid JWT: unable to parse or verify signature, token has invalid claims: token is expired"}"""

    /** Runs the start check with the answers given per token, and the token a renewal gives (or null). */
    private class Run(val answers: Map<String, Pair<Int, String>?>, val renewed: String?) {
        val asked = mutableListOf<String>()
        var renewals = 0
        var stillRefused = 0
        fun check(userId: String?): Verdict = runBlocking {
            SessionCheck.check(
                "old", userId,
                ask = { asked += it; answers[it] },
                renew = { renewals++; renewed },
                stillRefused = { stillRefused++ },
            )
        }
    }

    @Test fun anAliveSessionAsksOnceAndRenewsNothing() {
        val run = Run(mapOf("old" to (200 to user)), renewed = "new")
        assertEquals(Verdict.ALIVE, run.check(me))
        assertEquals(listOf("old"), run.asked)
        assertEquals(0, run.renewals)
    }

    @Test fun anExpiredTokenIsRenewedAndTheSessionKept() {
        val run = Run(mapOf("old" to expired, "new" to (200 to user)), renewed = "new")
        assertEquals(Verdict.ALIVE, run.check(me))
        assertEquals(listOf("old", "new"), run.asked)
        assertEquals(1, run.renewals)
    }

    @Test fun a401IsRenewedTheSameWay() {
        val run = Run(mapOf("old" to (401 to "{}"), "new" to (200 to user)), renewed = "new")
        assertEquals(Verdict.ALIVE, run.check(me))
        assertEquals(1, run.renewals)
    }

    @Test fun aRenewalRefusedAsInvalidSignsOut() {
        val run = Run(mapOf("old" to expired), renewed = null)
        assertEquals(Verdict.GONE, run.check(me))
        assertEquals(listOf("old"), run.asked)
    }

    @Test fun aRenewalThatFailsOtherwiseKeepsTheSignIn() {
        // A server error, no answer or being asked to slow down: the renewal gives the same token back.
        val run = Run(mapOf("old" to expired), renewed = "old")
        assertEquals(Verdict.UNKNOWN, run.check(me))
        assertEquals(listOf("old"), run.asked)
        assertEquals(1, run.renewals)
    }

    @Test fun aNewTokenTurnedDownAgainKeepsTheSignInWithoutALoop() {
        val run = Run(mapOf("old" to expired, "new" to expired), renewed = "new")
        assertEquals(Verdict.UNKNOWN, run.check(me))
        assertEquals(listOf("old", "new"), run.asked)
        assertEquals(1, run.renewals)
        assertEquals(1, run.stillRefused)
    }

    @Test fun aSessionOrAccountGoneSignsOutWithoutARenewal() {
        for (body in listOf("""{"error_code":"session_not_found"}""", """{"error_code":"user_not_found"}""")) {
            val run = Run(mapOf("old" to (403 to body)), renewed = "new")
            assertEquals(Verdict.GONE, run.check(me))
            assertEquals(0, run.renewals)
        }
    }

    @Test fun afterARenewalTheAnswerStillDecides() {
        val gone = Run(mapOf("old" to expired, "new" to (403 to """{"error_code":"session_not_found"}""")), renewed = "new")
        assertEquals(Verdict.GONE, gone.check(me))
        val noAnswer = Run(mapOf("old" to expired, "new" to null), renewed = "new")
        assertEquals(Verdict.UNKNOWN, noAnswer.check(me))
    }

    @Test fun otherFailuresKeepTheSignIn() {
        for (answer in listOf(null, 500 to "{}", 403 to "<html>Forbidden</html>", 429 to "{}")) {
            val run = Run(mapOf("old" to answer), renewed = "new")
            assertEquals(Verdict.UNKNOWN, run.check(me))
            assertEquals(0, run.renewals)
        }
    }

    /** The answer of a renewal is kept although what asked for it was given up while it was on its way (395). */
    @Test fun aRenewalGivenUpHalfwayIsStillKept() = runBlocking {
        var kept = ""
        var went = false
        val asked = launch(start = CoroutineStart.UNDISPATCHED) {
            SessionCheck.toTheEnd { delay(30); kept = "new" }
            delay(1)
            went = true
        }
        asked.cancel()
        asked.join()
        assertEquals("new", kept)
        // Only the renewal goes on: what asked for it stops there.
        assertFalse(went)
    }

    @Test fun noTokenIsSignedOut() = assertEquals(Verdict.GONE, runBlocking {
        SessionCheck.check(null, me, ask = { error("not asked") }, renew = { error("not renewed") })
    })
}
