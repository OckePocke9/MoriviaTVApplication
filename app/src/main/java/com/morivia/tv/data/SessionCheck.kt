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

    /**
     * Whether a refused question may only mean the token on this TV has run out (386): a 401, or a 403 whose answer
     * says the token is bad or expired. The account server answers an expired token on its own pages with 403; a TV
     * whose clock is behind keeps such a token, so it is renewed and the question asked once more before anything ends.
     */
    fun tokenRanOut(code: Int?, body: String?): Boolean =
        code == 401 || code == 403 && body.orEmpty().lowercase().let { "bad_jwt" in it || "token is expired" in it }

    /**
     * How far the TV's time of day was ahead of the server's when a token came (395; negative: behind): the server
     * writes into it when it was given ([issuedMs]). Null when it does not say.
     */
    fun clockAhead(issuedMs: Long?, nowMs: Long): Long? = issuedMs?.let { nowMs - it }

    /**
     * Whether a token that runs out at [expiresMs], the server's time, is still good for a minute. [ahead] takes the
     * TV's own error off its clock: a TV an hour or more ahead renewed its session at every single request (395).
     */
    fun stillGood(expiresMs: Long?, ahead: Long?, nowMs: Long): Boolean =
        expiresMs != null && expiresMs - (nowMs - (ahead ?: 0L)) > 60_000

    /**
     * Runs a renewal to its end also when what asked for it is given up meanwhile (395: a setting changed again, the app
     * left): the server has replaced the sign-in by then, and an answer thrown away left this TV with the used one.
     */
    suspend fun <T> toTheEnd(renewal: suspend () -> T): T =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { renewal() }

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

    /**
     * The whole check at start (386). [ask] puts the question with a token and gives the answer (null: none came),
     * [renew] marks that token as turned down and gives the token after a renewal: null when the renewal was refused
     * as invalid (the session is then cleared), the same token when it failed in any other way.
     * An answer that only says the token ran out never ends anything by itself: the token is renewed once and the
     * question asked once more. Gone only when the renewal is refused as invalid, or the answer says the session or
     * the account is gone; a renewal that fails otherwise, or a new token turned down again, keeps the sign-in.
     */
    suspend fun check(
        token: String?,
        userId: String?,
        ask: suspend (String) -> Pair<Int, String>?,
        renew: suspend (String) -> String?,
        stillRefused: () -> Unit = {},
    ): Verdict {
        if (token == null) return Verdict.GONE
        val answer = ask(token)
        if (!tokenRanOut(answer?.first, answer?.second)) return verdict(answer?.first, answer?.second, userId)
        val fresh = renew(token) ?: return Verdict.GONE
        if (fresh == token) return Verdict.UNKNOWN
        val again = ask(fresh)
        if (tokenRanOut(again?.first, again?.second)) {
            stillRefused()
            return Verdict.UNKNOWN
        }
        return verdict(again?.first, again?.second, userId)
    }
}
