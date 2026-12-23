package com.morivia.tv.data

import org.json.JSONObject

/**
 * What went wrong on a sign-in page (386), so the page can say it in words of its own. Decided by the kind of
 * failure, the server's status and its error code; the message words are read only for the older answers that have no
 * error code, and only where the status already says it is a sign-in refusal.
 */
enum class SignInError {
    NO_NETWORK, TIMED_OUT, TOO_MANY, NOT_CONFIRMED, EXISTS, WEAK_PASSWORD, SIGNUP_CLOSED, WRONG, SIGNUP_REFUSED, FAILED;

    companion object {
        /** [e] from a sign-in call; [signUp] when an account was being made. */
        fun of(e: Throwable, signUp: Boolean): SignInError {
            if (e is java.net.SocketTimeoutException || e is java.io.InterruptedIOException) return TIMED_OUT
            if (e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.NoRouteToHostException) {
                return NO_NETWORK
            }
            if (e !is AccountException) return FAILED
            if (e.tooMany) return TOO_MANY
            return of(e.code, errorCode(e.body), signUp)
        }

        /** [status] and [errorCode] (the server's error_code, or null) of a refused sign-in call. */
        fun of(status: Int, errorCode: String?, signUp: Boolean): SignInError {
            if (status == 429) return TOO_MANY
            when (errorCode) {
                "over_request_rate_limit", "over_email_send_rate_limit" -> return TOO_MANY
                "email_not_confirmed" -> return NOT_CONFIRMED
                "user_already_exists", "email_exists" -> return EXISTS
                "weak_password" -> return WEAK_PASSWORD
                "signup_disabled", "email_provider_disabled" -> return SIGNUP_CLOSED
                "invalid_credentials" -> return WRONG
            }
            return when {
                signUp && status in 400..499 -> SIGNUP_REFUSED
                !signUp && status == 400 -> WRONG
                else -> FAILED
            }
        }

        /**
         * The server's error code: "error_code" in newer answers; in older ones the sign-in refusal for an address not
         * yet confirmed has none, and is told by its fixed description.
         */
        internal fun errorCode(body: String?): String? {
            val o = runCatching { JSONObject(body.orEmpty()) }.getOrNull() ?: return null
            o.optString("error_code").trim().takeIf { it.isNotEmpty() && it != "null" }?.let { return it }
            val description = (o.optString("error_description").ifBlank { o.optString("msg") }).lowercase()
            return if ("email not confirmed" in description) "email_not_confirmed" else null
        }
    }
}
