package com.morivia.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a sign-in page says for each failure (386). */
class SignInErrorTest {
    private fun refused(code: Int, body: String, retryAfter: Boolean = false) = AccountException("x", code, body, retryAfter)

    @Test fun noNetworkAndTimeout() {
        assertEquals(SignInError.NO_NETWORK, SignInError.of(java.net.UnknownHostException(), signUp = false))
        assertEquals(SignInError.NO_NETWORK, SignInError.of(java.net.ConnectException(), signUp = true))
        assertEquals(SignInError.NO_NETWORK, SignInError.of(java.net.NoRouteToHostException(), signUp = false))
        assertEquals(SignInError.TIMED_OUT, SignInError.of(java.net.SocketTimeoutException(), signUp = false))
        assertEquals(SignInError.TIMED_OUT, SignInError.of(java.io.InterruptedIOException(), signUp = true))
        assertEquals(SignInError.FAILED, SignInError.of(java.io.IOException(), signUp = false))
        assertEquals(SignInError.FAILED, SignInError.of(IllegalStateException(), signUp = false))
    }

    @Test fun tooMany() {
        assertEquals(SignInError.TOO_MANY, SignInError.of(refused(429, ""), signUp = false))
        assertEquals(SignInError.TOO_MANY, SignInError.of(refused(503, "", retryAfter = true), signUp = true))
        assertEquals(SignInError.TOO_MANY, SignInError.of(refused(400, """{"error_code":"over_email_send_rate_limit"}"""), signUp = true))
        assertEquals(SignInError.FAILED, SignInError.of(refused(503, ""), signUp = false))
    }

    @Test fun byErrorCode() {
        assertEquals(SignInError.NOT_CONFIRMED, SignInError.of(refused(400, """{"error_code":"email_not_confirmed","msg":"x"}"""), signUp = false))
        assertEquals(SignInError.EXISTS, SignInError.of(refused(422, """{"error_code":"user_already_exists"}"""), signUp = true))
        assertEquals(SignInError.EXISTS, SignInError.of(refused(422, """{"error_code":"email_exists"}"""), signUp = true))
        assertEquals(SignInError.WEAK_PASSWORD, SignInError.of(refused(422, """{"error_code":"weak_password"}"""), signUp = true))
        assertEquals(SignInError.SIGNUP_CLOSED, SignInError.of(refused(422, """{"error_code":"signup_disabled"}"""), signUp = true))
        assertEquals(SignInError.WRONG, SignInError.of(refused(400, """{"error_code":"invalid_credentials"}"""), signUp = false))
    }

    @Test fun olderAnswersWithoutCode() {
        assertEquals(SignInError.NOT_CONFIRMED, SignInError.of(refused(400, """{"error":"invalid_grant","error_description":"Email not confirmed"}"""), signUp = false))
        assertEquals(SignInError.WRONG, SignInError.of(refused(400, """{"error":"invalid_grant","error_description":"Invalid login credentials"}"""), signUp = false))
        assertEquals(SignInError.SIGNUP_REFUSED, SignInError.of(refused(422, "{}"), signUp = true))
        assertEquals(SignInError.FAILED, SignInError.of(refused(500, ""), signUp = false))
        assertEquals(SignInError.FAILED, SignInError.of(refused(401, "not json"), signUp = false))
    }

    @Test fun errorCodeReading() {
        assertNull(SignInError.errorCode(null))
        assertNull(SignInError.errorCode("not json"))
        assertNull(SignInError.errorCode("""{"error_code":null}"""))
        assertEquals("weak_password", SignInError.errorCode("""{"error_code":" weak_password "}"""))
    }

    @Test fun oldCodeRequestOnlyForAMissingFunction() {
        assertTrue(TvCode.noSuchFunction(404, """{"code":"PGRST202","message":"x"}"""))
        assertTrue(TvCode.noSuchFunction(404, ""))
        assertFalse(TvCode.noSuchFunction(404, """{"code":"PGRST116"}"""))
        assertFalse(TvCode.noSuchFunction(400, """{"code":"PGRST202"}"""))
        assertFalse(TvCode.noSuchFunction(429, ""))
    }
}
