package com.morivia.tv.data

import org.json.JSONObject

/**
 * The check at every start whether the signed-in account still exists: the server is asked who the
 * session belongs to. Only a clear answer that it is gone leaves the account; when the server or the network cannot
 * answer (no answer, a timeout, a server error, an answer that cannot be read), the session is kept.
 */
object SessionCheck {
    private val ENDED = listOf(
        "refresh_token_not_found", "refresh token not found", "invalid refresh token", "refresh_token_already_used",
        "already used", "invalid_grant", "session_not_found", "session not found", "session_expired", "session expired",
    )
    private val MISSING = ENDED + listOf("user_not_found", "user not found", "does not exist", "user_banned", "bad_jwt")

    /**
     * Whether a refused renewal means the session has ended (383): a 400, 401 or 403 whose answer says the refresh
     * token is not found, invalid or already used, or the session is not found or expired. Everything else keeps it.
     */
    fun refreshRefused(code: Int, body: String?): Boolean =
        code in setOf(400, 401, 403) && body.orEmpty().lowercase().let { text -> ENDED.any { it in text } }

    /** Whether an answer says the session, token or user does not exist. */
    fun sessionMissing(body: String?): Boolean = body.orEmpty().lowercase().let { text -> MISSING.any { it in text } }

    enum class Verdict { ALIVE, GONE, UNKNOWN }

    /**
     * [code] is the server's status for the question (null when no answer came: no network or a timeout), [body] its
     * answer and [userId] the account this TV believes it is signed in to.
     */
    fun verdict(code: Int?, body: String?, userId: String?): Verdict = when {
        code == null -> Verdict.UNKNOWN
        code == 401 -> Verdict.GONE
        // A 403 or 404 counts only when it says the session, token or user does not exist: a proxy in front of the
        // server can answer 403 without any of that (383).
        (code == 403 || code == 404) && sessionMissing(body) -> Verdict.GONE
        code !in 200..299 -> Verdict.UNKNOWN
        else -> runCatching { JSONObject(body.orEmpty()) }.getOrNull()?.let { user ->
            val id = user.optString("id").trim()
            val email = user.optString("email").trim()
            when {
                id.isEmpty() -> Verdict.UNKNOWN
                // Another account than the one kept here, or one without an email: not a session to keep.
                userId != null && id != userId -> Verdict.GONE
                email.isEmpty() || email == "null" -> Verdict.GONE
                else -> Verdict.ALIVE
            }
        } ?: Verdict.UNKNOWN
    }
}
