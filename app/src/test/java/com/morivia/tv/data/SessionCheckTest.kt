package com.morivia.tv.data

import com.morivia.tv.data.SessionCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionCheckTest {
    private val me = "11111111-2222-3333-4444-555555555555"
    private val user = """{"id":"$me","email":"viewer@example.com"}"""

    @Test fun accountExists() = assertEquals(Verdict.ALIVE, SessionCheck.verdict(200, user, me))

    @Test fun accountGone() {
        assertEquals(Verdict.GONE, SessionCheck.verdict(401, "", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(403, """{"error_code":"user_not_found"}""", me))
        assertEquals(Verdict.GONE, SessionCheck.verdict(404, "", me))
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
}
