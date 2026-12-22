package com.morivia.tv.data

import com.morivia.tv.data.SessionCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
}
