package com.morivia.tv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRetryTest {
    @Test fun serverTroubleIsAskedAgain() {
        listOf(408, 500, 502, 503, 504, 520, 522, 526, 530).forEach { assertTrue("$it", AuthRetry.status(it)) }
    }

    @Test fun answersAreNotAskedAgain() {
        listOf(200, 400, 401, 403, 404, 429, 505, 527).forEach { assertFalse("$it", AuthRetry.status(it)) }
    }

    @Test fun connectionTroubleIsAskedAgain() {
        assertTrue(AuthRetry.error(java.net.UnknownHostException()))
        assertTrue(AuthRetry.error(java.net.ConnectException()))
        assertTrue(AuthRetry.error(javax.net.ssl.SSLHandshakeException("x")))
        assertFalse(AuthRetry.error(java.net.SocketTimeoutException()))
    }
}
