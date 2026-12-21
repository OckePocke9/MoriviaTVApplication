package com.morivia.tv.data

import org.json.JSONObject

/**
 * The check at every start whether the signed-in account still exists, as Nuvio TV does: the server is asked who the
 * session belongs to. Only a clear answer that it is gone leaves the account; when the server or the network cannot
 * answer (no answer, a timeout, a server error, an answer that cannot be read), the session is kept.
 */
object SessionCheck {
    enum class Verdict { ALIVE, GONE, UNKNOWN }

    /**
     * [code] is the server's status for the question (null when no answer came: no network or a timeout), [body] its
     * answer and [userId] the account this TV believes it is signed in to.
     */
    fun verdict(code: Int?, body: String?, userId: String?): Verdict = when {
        code == null -> Verdict.UNKNOWN
        code == 401 || code == 403 || code == 404 -> Verdict.GONE
        code !in 200..299 -> Verdict.UNKNOWN
        else -> runCatching { JSONObject(body.orEmpty()) }.getOrNull()?.let { user ->
            val id = user.optString("id").trim()
            val email = user.optString("email").trim()
            when {
                id.isEmpty() -> Verdict.UNKNOWN
                // Another account than the one kept here, or one without an email: not a session to keep (Nuvio TV).
                userId != null && id != userId -> Verdict.GONE
                email.isEmpty() || email == "null" -> Verdict.GONE
                else -> Verdict.ALIVE
            }
        } ?: Verdict.UNKNOWN
    }
}
