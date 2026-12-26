package com.morivia.tv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The sign-in code (build 375): the account server makes the code (`tv_start`), says how long it
 * lives and how often it may be asked about, and answers each question with a status (`tv_status`). A code that has
 * run out shows that it has, and the viewer asks for a new one.
 */
object TvCode {
    /** Never asked about more often than this, whatever the server says. */
    const val POLL_FLOOR_MS = 2_000L

    /**
     * Whether the server answered that the function asked for does not exist in that form (386): PostgREST's 404 with
     * its code PGRST202. Then the code is asked for in the older form.
     */
    fun noSuchFunction(status: Int, body: String?): Boolean =
        status == 404 && (body.isNullOrBlank() || runCatching { org.json.JSONObject(body).optString("code") }.getOrNull().let { it == null || it.isEmpty() || it == "PGRST202" })

    /** The longest a code can live (the server keeps one for ten minutes). */
    const val LONGEST_MS = 10 * 60_000L

    /**
     * The clock every code is counted on (395): the time since the TV started, which nobody sets. A TV whose time of day
     * was ahead of the server's took each new code for one that had already run out, and could not sign in with it.
     */
    fun now(): Long = android.os.SystemClock.elapsedRealtime()

    /** What `tv_start` gave: the code, when it runs out (on the clock of [now]) and how often it may be asked about. */
    data class Started(val code: String, val expiresAtMs: Long, val pollMs: Long)

    /** What `tv_status` said about a code. */
    sealed interface Status {
        data object Pending : Status
        data class Approved(val ticket: String) : Status
        /** Run out, or no such code for this TV any more. */
        data object Expired : Status
    }

    /**
     * Reads `tv_start`'s answer (one row, as a list or an object); null when it holds no code. [nowMs]: when it came, on
     * the clock of [now]; [serverNowMs]: the server's own time of day in the same answer, when it said one.
     */
    fun parseStart(text: String, nowMs: Long, serverNowMs: Long?): Started? {
        val row = firstRow(text) ?: return null
        val code = row.optString("code").trim()
        if (code.isEmpty() || code == "null") return null
        val expires = parseTime(row.optString("expires_at"))
        // Both times are the server's, so the TV's own does not count. A code just made has not run out: a time left
        // that says so, or none, is taken as the ten minutes the server gives; it says itself when a code is over.
        val left = if (expires != null && serverNowMs != null) (expires - serverNowMs).takeIf { it > 0 }?.coerceAtMost(LONGEST_MS) ?: LONGEST_MS else LONGEST_MS
        val poll = row.optLong("poll_interval_ms", POLL_FLOOR_MS).coerceAtLeast(POLL_FLOOR_MS)
        return Started(code, nowMs + left, poll)
    }

    /** Reads `tv_status`'s answer. An approval without its ticket is still pending. */
    fun parseStatus(text: String): Status {
        val row = firstRow(text) ?: return Status.Pending
        return when (row.optString("status")) {
            "approved" -> row.optString("ticket").takeIf { it.isNotBlank() && it != "null" }?.let { Status.Approved(it) } ?: Status.Pending
            "expired", "unknown" -> Status.Expired
            else -> Status.Pending
        }
    }

    private fun firstRow(text: String): JSONObject? {
        val t = text.trim()
        return runCatching {
            when {
                t.startsWith("[") -> JSONArray(t).optJSONObject(0)
                t.startsWith("{") -> JSONObject(t)
                else -> null
            }
        }.getOrNull()
    }

    private val TIME = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?\s*(Z|[+-]\d{2}(?::?\d{2})?)?""")

    /** A server time such as 2026-12-21T19:10:00.123456+00:00, in milliseconds; null when it cannot be read. */
    fun parseTime(text: String?): Long? {
        val m = TIME.matchEntire(text?.trim() ?: return null) ?: return null
        val g = m.groupValues
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
        var ms = cal.timeInMillis + (g[7].take(3).padEnd(3, '0').takeIf { g[7].isNotEmpty() }?.toLong() ?: 0L)
        val zone = g[8]
        if (zone.isNotEmpty() && zone != "Z") {
            val sign = if (zone[0] == '-') -1 else 1
            val digits = zone.substring(1).replace(":", "")
            val hours = digits.take(2).toInt()
            val minutes = digits.drop(2).takeIf { it.isNotEmpty() }?.toInt() ?: 0
            ms -= sign * (hours * 3_600_000L + minutes * 60_000L)
        }
        return ms
    }
}

/**
 * Runs [work] up to [attempts] times, [gapMs] apart, until it succeeds, as the start-up fetch does (three tries,
 * three seconds apart). True when one try succeeded.
 */
suspend fun tryTimes(
    attempts: Int,
    gapMs: Long,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    work: suspend () -> Unit,
): Boolean = tryAfter(List(attempts - 1) { gapMs }, sleep, work)

/** The same with a pause of its own before each new try (395): one try more than there are [gaps]. */
suspend fun tryAfter(
    gaps: List<Long>,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    work: suspend () -> Unit,
): Boolean {
    for (attempt in 0..gaps.size) {
        try {
            work()
            return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt < gaps.size) sleep(gaps[attempt])
        }
    }
    return false
}
