package com.morivia.tv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignUpSessionTest {
    @Test
    fun aSignUpWithoutEmailConfirmationIsSignedInAtOnce() {
        val answer = JSONObject().put("access_token", "a").put("refresh_token", "r").put("user", JSONObject().put("id", "u"))
        assertEquals("a" to "r", sessionTokensIn(answer))
        val wrapped = JSONObject().put("session", JSONObject().put("access_token", "a").put("refresh_token", "r"))
        assertEquals("a" to "r", sessionTokensIn(wrapped))
    }

    @Test
    fun aSignUpThatAsksForConfirmationShowsTheCheckYourEmailCard() {
        // The server answers with the new user only: no session, so the card asking to confirm the address shows.
        val answer = JSONObject().put("id", "u").put("email", "x@y.z").put("confirmation_sent_at", "now")
        assertNull(sessionTokensIn(answer))
        assertNull(sessionTokensIn(JSONObject().put("session", JSONObject.NULL)))
    }
}
